#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

APPLICATION_RELEASE_NAME="${APPLICATION_RELEASE_NAME:-kubeoptix-configurations}"
NAMESPACE="${NAMESPACE:-shiftwise-ai}"
APPLICATION_CHART_PATH="${APPLICATION_CHART_PATH:-${REPO_ROOT}/helm/configurations-api}"
INSTALL_APPLICATION="${INSTALL_APPLICATION:-true}"
COPY_GIT_SOURCE_SECRET="${COPY_GIT_SOURCE_SECRET:-true}"
GIT_SOURCE_SECRET_NAME="${GIT_SOURCE_SECRET_NAME:-gitlab}"
GIT_SOURCE_SECRET_NAMESPACE="${GIT_SOURCE_SECRET_NAMESPACE:-github-auth}"
RUN_POST_INSTALL_CLEANUP="${RUN_POST_INSTALL_CLEANUP:-true}"
APPLICATION_HELM_ARGS="${APPLICATION_HELM_ARGS:-}"
WAIT_FOR_APPLICATION_BUILD="${WAIT_FOR_APPLICATION_BUILD:-true}"
APPLICATION_BUILD_TIMEOUT_SECONDS="${APPLICATION_BUILD_TIMEOUT_SECONDS:-1800}"
APPLICATION_BUILD_POLL_INTERVAL_SECONDS="${APPLICATION_BUILD_POLL_INTERVAL_SECONDS:-5}"
WAIT_FOR_APPLICATION_ROLLOUT="${WAIT_FOR_APPLICATION_ROLLOUT:-true}"
APPLICATION_ROLLOUT_TIMEOUT_SECONDS="${APPLICATION_ROLLOUT_TIMEOUT_SECONDS:-900}"
APPLICATION_ROLLOUT_POLL_INTERVAL_SECONDS="${APPLICATION_ROLLOUT_POLL_INTERVAL_SECONDS:-5}"
REQUIRE_GIT_SOURCE_SECRET="${REQUIRE_GIT_SOURCE_SECRET:-false}"
BUILD_SOURCE_SECRET_ENABLED="true"

detect_kube_client() {
  if command -v oc >/dev/null 2>&1; then
    echo "oc"
    return
  fi

  if command -v kubectl >/dev/null 2>&1; then
    echo "kubectl"
    return
  fi
}

check_cluster_access() {
  local kube_client="${1}"

  if [[ -z "${kube_client}" ]]; then
    echo "ERROR: Neither 'oc' nor 'kubectl' was found in PATH." >&2
    return 1
  fi

  if [[ "${kube_client}" == "oc" ]]; then
    if ! oc whoami >/dev/null 2>&1; then
      echo "ERROR: OpenShift cluster is not reachable with current 'oc' context." >&2
      echo "Hint: run 'oc login ...' and verify with 'oc whoami'." >&2
      return 1
    fi
  else
    if ! kubectl cluster-info >/dev/null 2>&1; then
      echo "ERROR: Kubernetes cluster is not reachable with current 'kubectl' context." >&2
      echo "Hint: configure kubeconfig and verify with 'kubectl cluster-info'." >&2
      return 1
    fi
  fi

  if ! helm ls --all-namespaces >/dev/null 2>&1; then
    echo "ERROR: Helm cannot reach the Kubernetes API server with current kube context." >&2
    echo "Hint: verify KUBECONFIG/current-context and test with 'helm ls -A'." >&2
    return 1
  fi
}

ensure_settings_key() {
  local kube_client="${1}"
  shift
  local manifest secret claim existing mounts pod container mounted_claim mount_path
  local -a secrets claims

  manifest="$(helm template "${APPLICATION_RELEASE_NAME}" "${APPLICATION_CHART_PATH}" "$@" \
    --set statefulSet.enabled=true --show-only templates/statefulset.yaml)"
  mapfile -t secrets < <(printf '%s\n' "${manifest}" | sed -n 's/^[[:space:]]*secretName: "\(.*\)"$/\1/p')
  mapfile -t claims < <(printf '%s\n' "${manifest}" | sed -n 's/^[[:space:]]*claimName: "\(.*\)"$/\1/p')
  if (( ${#secrets[@]} != 1 || ${#claims[@]} != 1 )); then
    echo "ERROR: Cannot determine the settings Secret and PVC from the rendered StatefulSet." >&2
    return 1
  fi
  secret="${secrets[0]}"
  claim="${claims[0]}"
  existing="$("${kube_client}" get secret "${secret}" --namespace "${NAMESPACE}" \
    --ignore-not-found --output name)"
  if [[ -n "${existing}" ]]; then
    return
  fi
  if printf '%s\n' "${manifest}" | grep -Eq 'KUBEOPTIX_STORAGE_CONFIGURATION_DIR|kubeoptix\.storage\.configuration-dir'; then
    echo "ERROR: Provision the settings Secret manually when using a custom configuration directory." >&2
    return 1
  fi
  if ! command -v openssl >/dev/null 2>&1; then
    echo "ERROR: openssl is required to generate the settings encryption key." >&2
    return 1
  fi
  mounts="$("${kube_client}" get pods --namespace "${NAMESPACE}" \
    --output 'go-template={{range .items}}{{if eq .status.phase "Running"}}{{$pod := .}}{{range .spec.volumes}}{{if .persistentVolumeClaim}}{{$claim := .persistentVolumeClaim.claimName}}{{$volume := .name}}{{range $pod.spec.containers}}{{$container := .name}}{{range .volumeMounts}}{{if and (eq .name $volume) (not .subPath) (not .subPathExpr)}}{{printf "%s\t%s\t%s\t%s\n" $pod.metadata.name $container $claim .mountPath}}{{end}}{{end}}{{end}}{{end}}{{end}}{{end}}{{end}}')"
  while IFS=$'\t' read -r pod container mounted_claim mount_path; do
    if [[ "${mounted_claim}" != "${claim}" || "${mount_path}" != "/app/data" ]]; then
      continue
    fi
    if ! "${kube_client}" exec -i --namespace "${NAMESPACE}" "${pod}" --container "${container}" \
      -- sh -s -- /app/data < "${REPO_ROOT}/scripts/check-settings-storage.sh"; then
      echo "ERROR: Existing settings or inaccessible storage; restore the original settings Secret." >&2
      return 1
    fi
    openssl rand -base64 32 | "${kube_client}" create secret generic "${secret}" \
      --namespace "${NAMESPACE}" --from-file=settings-key=/dev/stdin
    return
  done <<< "${mounts}"
  echo "ERROR: No running pod mounts PVC '${claim}' at /app/data; provision the Secret manually." >&2
  return 1
}

wait_for_application_build() {
  local kube_client="${1}"
  local build_name="${2:-}"
  local buildconfig_name=""
  local build_phase=""
  local deadline="0"
  local missing_polls=0

  if [[ "${WAIT_FOR_APPLICATION_BUILD}" != "true" ]]; then
    return
  fi

  if [[ "${kube_client}" != "oc" ]]; then
    echo "Skipping build wait because OpenShift CLI (oc) is not available."
    return
  fi

  if [[ -z "${build_name}" ]]; then
    buildconfig_name="$(oc get buildconfig \
      --namespace "${NAMESPACE}" \
      --selector "app.kubernetes.io/instance=${APPLICATION_RELEASE_NAME}" \
      --output 'jsonpath={.items[0].metadata.name}' 2>/dev/null || true)"

    if [[ -z "${buildconfig_name}" ]]; then
      echo "No BuildConfig found for release '${APPLICATION_RELEASE_NAME}' in namespace '${NAMESPACE}'."
      return
    fi

    build_name="$(oc get buildconfig "${buildconfig_name}" \
      --namespace "${NAMESPACE}" \
      --output 'jsonpath={.metadata.name}-{.status.lastVersion}' 2>/dev/null || true)"
  fi

  # Accept plain names and qualified references such as build.build.openshift.io/<name>.
  build_name="${build_name##*/}"

  if [[ -z "${build_name}" ]]; then
    echo "No build found to wait for in namespace '${NAMESPACE}'."
    return
  fi

  echo "Waiting for build '${build_name}' to finish."
  local start_seconds="${SECONDS}"
  deadline=$((start_seconds + APPLICATION_BUILD_TIMEOUT_SECONDS))

  local last_phase=""
  local last_heartbeat="${start_seconds}"

  while (( SECONDS < deadline )); do
    build_phase="$(oc get builds.build.openshift.io "${build_name}" \
      --namespace "${NAMESPACE}" \
      --output 'jsonpath={.status.phase}' 2>/dev/null || true)"

    case "${build_phase}" in
      Complete)
        echo "Build '${build_name}' completed successfully."
        return
        ;;
      Failed|Error|Cancelled)
        echo "ERROR: Build '${build_name}' finished with phase '${build_phase}'." >&2
        echo "Recent build log:" >&2
        oc logs "build/${build_name}" --namespace "${NAMESPACE}" --tail=100 >&2 || true
        return 1
        ;;
      "")
        missing_polls=$((missing_polls + 1))
        if (( missing_polls >= 6 )); then
          echo "ERROR: Build '${build_name}' was not found in namespace '${NAMESPACE}'." >&2
          return 1
        fi
        ;;
      New|Pending|Running)
        missing_polls=0
        if [[ "${build_phase}" != "${last_phase}" ]]; then
          echo "Build '${build_name}' is in phase '${build_phase}'."
        elif (( SECONDS - last_heartbeat >= 60 )); then
          echo "Build '${build_name}' is still '${build_phase}' after $((SECONDS - start_seconds))s (native builds can take a while)."
          last_heartbeat="${SECONDS}"
        fi
        ;;
      *)
        missing_polls=0
        echo "Build '${build_name}' is in phase '${build_phase}', waiting..."
        ;;
    esac

    last_phase="${build_phase}"
    sleep "${APPLICATION_BUILD_POLL_INTERVAL_SECONDS}"
  done

  echo "ERROR: Timed out waiting for build '${build_name}' after ${APPLICATION_BUILD_TIMEOUT_SECONDS}s." >&2
  oc logs "build/${build_name}" --namespace "${NAMESPACE}" --tail=100 >&2 || true
  return 1
}

start_application_build() {
  local kube_client="${1}"
  local buildconfig_name=""
  local build_name=""
  local last_version=""
  local latest_build_name=""
  local latest_build_phase=""

  if [[ "${kube_client}" != "oc" ]]; then
    echo "Skipping build trigger because OpenShift CLI (oc) is not available."
    return
  fi

  buildconfig_name="$(oc get buildconfig \
    --namespace "${NAMESPACE}" \
    --selector "app.kubernetes.io/instance=${APPLICATION_RELEASE_NAME}" \
    --output 'jsonpath={.items[0].metadata.name}' 2>/dev/null || true)"

  if [[ -z "${buildconfig_name}" ]]; then
    echo "No BuildConfig found for release '${APPLICATION_RELEASE_NAME}' in namespace '${NAMESPACE}'. Skipping build trigger."
    return
  fi

  # The chart's ConfigChange/ImageChange triggers may have already started a build
  # as a side effect of 'helm upgrade --install'. Reuse it instead of queuing a
  # redundant manual build that would otherwise sit behind it (runPolicy: Serial)
  # and make the script look stuck.
  last_version="$(oc get buildconfig "${buildconfig_name}" \
    --namespace "${NAMESPACE}" \
    --output 'jsonpath={.status.lastVersion}' 2>/dev/null || true)"

  if [[ -n "${last_version}" && "${last_version}" != "0" ]]; then
    latest_build_name="${buildconfig_name}-${last_version}"
    latest_build_phase="$(oc get builds.build.openshift.io "${latest_build_name}" \
      --namespace "${NAMESPACE}" \
      --output 'jsonpath={.status.phase}' 2>/dev/null || true)"

    case "${latest_build_phase}" in
      New|Pending|Running)
        echo "Build '${latest_build_name}' was already triggered automatically (phase '${latest_build_phase}'). Waiting for it instead of starting a new one."
        wait_for_application_build "${kube_client}" "${latest_build_name}"
        return
        ;;
    esac
  fi

  echo "Starting a new build from BuildConfig '${buildconfig_name}'."
  build_name="$(oc start-build "${buildconfig_name}" --namespace "${NAMESPACE}" --output name 2>/dev/null || true)"

  if [[ -z "${build_name}" ]]; then
    echo "ERROR: Failed to start a new build from BuildConfig '${buildconfig_name}'." >&2
    return 1
  fi

  build_name="${build_name##*/}"
  echo "Triggered build '${build_name}'."
  wait_for_application_build "${kube_client}" "${build_name}"
}

get_application_image_id() {
  local kube_client="${1}"
  local image_stream_tag=""
  local image_id=""

  if [[ "${kube_client}" == "oc" ]]; then
    image_stream_tag="$(oc get buildconfig \
      --namespace "${NAMESPACE}" \
      --selector "app.kubernetes.io/instance=${APPLICATION_RELEASE_NAME}" \
      --output 'jsonpath={.items[0].spec.output.to.name}' 2>/dev/null || true)"

    if [[ -n "${image_stream_tag}" ]]; then
      image_id="$(oc get istag "${image_stream_tag}" \
        --namespace "${NAMESPACE}" \
        --output 'jsonpath={.image.metadata.name}' 2>/dev/null || true)"
    fi

    if [[ -z "${image_id}" ]]; then
      image_id="$(oc get istag "${APPLICATION_RELEASE_NAME}:latest" \
        --namespace "${NAMESPACE}" \
        --output 'jsonpath={.image.metadata.name}' 2>/dev/null || true)"
    fi

    if [[ -z "${image_id}" ]]; then
      image_id="$(oc get is "${APPLICATION_RELEASE_NAME}" \
        --namespace "${NAMESPACE}" \
        --output 'jsonpath={.status.tags[?(@.tag=="latest")].items[0].image}' 2>/dev/null || true)"
    fi
  fi

  if [[ -z "${image_id}" && -n "${kube_client}" ]]; then
    image_id="$("${kube_client}" get pods \
      --namespace "${NAMESPACE}" \
      --selector "app.kubernetes.io/instance=${APPLICATION_RELEASE_NAME}" \
      --output 'jsonpath={.items[0].status.containerStatuses[0].imageID}' 2>/dev/null || true)"
  fi

  echo "${image_id}"
}

restart_application_workload() {
  local kube_client="${1}"
  local workload=""

  if [[ -z "${kube_client}" ]]; then
    return
  fi

  workload="$("${kube_client}" get statefulset,deployment \
    --namespace "${NAMESPACE}" \
    --selector "app.kubernetes.io/instance=${APPLICATION_RELEASE_NAME}" \
    --output 'jsonpath={.items[0].kind}/{.items[0].metadata.name}' 2>/dev/null || true)"
  workload="$(echo "${workload}" | tr '[:upper:]' '[:lower:]')"

  if [[ -z "${workload}" || "${workload}" == "/" ]]; then
    if "${kube_client}" get statefulset "${APPLICATION_RELEASE_NAME}" --namespace "${NAMESPACE}" >/dev/null 2>&1; then
      workload="statefulset/${APPLICATION_RELEASE_NAME}"
    fi
  fi

  if [[ -n "${workload}" && "${workload}" != "/" ]]; then
    echo "Triggering rollout restart for '${workload}' in namespace '${NAMESPACE}'."
    "${kube_client}" rollout restart "${workload}" --namespace "${NAMESPACE}"
  fi
}

wait_for_application_rollout() {
  local kube_client="${1}"
  local workload=""

  if [[ "${WAIT_FOR_APPLICATION_ROLLOUT}" != "true" ]]; then
    return
  fi

  workload="$("${kube_client}" get statefulset,deployment \
    --namespace "${NAMESPACE}" \
    --selector "app.kubernetes.io/instance=${APPLICATION_RELEASE_NAME}" \
    --output 'jsonpath={.items[0].kind}/{.items[0].metadata.name}' 2>/dev/null || true)"
  workload="$(echo "${workload}" | tr '[:upper:]' '[:lower:]')"

  if [[ -z "${workload}" || "${workload}" == "/" ]]; then
    if "${kube_client}" get statefulset "${APPLICATION_RELEASE_NAME}" --namespace "${NAMESPACE}" >/dev/null 2>&1; then
      workload="statefulset/${APPLICATION_RELEASE_NAME}"
    else
      echo "No workload found for release '${APPLICATION_RELEASE_NAME}' in namespace '${NAMESPACE}'. Skipping rollout wait."
      return
    fi
  fi

  echo "Waiting for '${workload}' to become available in namespace '${NAMESPACE}'."
  if "${kube_client}" rollout status "${workload}" --namespace "${NAMESPACE}" --timeout="${APPLICATION_ROLLOUT_TIMEOUT_SECONDS}s"; then
    echo "Workload '${workload}' is ready."
    return
  fi

  echo "ERROR: Timed out waiting for '${workload}' to become ready after ${APPLICATION_ROLLOUT_TIMEOUT_SECONDS}s." >&2
  "${kube_client}" get pods --namespace "${NAMESPACE}" \
    --selector "app.kubernetes.io/instance=${APPLICATION_RELEASE_NAME}" >&2 || true
  return 1
}

copy_git_source_secret() {
  local kube_client="${1}"
  local source_secret_name="${GIT_SOURCE_SECRET_NAME}"
  local source_namespace="${GIT_SOURCE_SECRET_NAMESPACE}"
  local discovered_namespace=""
  local candidate_secret_name=""
  local common_secret_name=""

  if [[ "${COPY_GIT_SOURCE_SECRET}" != "true" ]]; then
    return
  fi

  if "${kube_client}" get secret "${source_secret_name}" --namespace "${NAMESPACE}" >/dev/null 2>&1; then
    echo "Using existing Git source secret '${source_secret_name}' in namespace '${NAMESPACE}'."
    return
  fi

  for common_secret_name in gitlab github-auth github git source-secret scm; do
    if "${kube_client}" get secret "${common_secret_name}" --namespace "${NAMESPACE}" >/dev/null 2>&1; then
      echo "Configured Git source secret '${source_secret_name}' was not found in namespace '${NAMESPACE}'."
      echo "Using discovered Git source secret '${common_secret_name}' in namespace '${NAMESPACE}'."
      GIT_SOURCE_SECRET_NAME="${common_secret_name}"
      return
    fi
  done

  candidate_secret_name="$("${kube_client}" get secret \
    --namespace "${NAMESPACE}" \
    --output jsonpath='{range .items[*]}{.metadata.name}{"\t"}{.type}{"\n"}{end}' 2>/dev/null \
    | awk '$2=="kubernetes.io/basic-auth" && $1 ~ /(git|github|gitlab|scm)/ { print $1; exit }' || true)"

  if [[ -z "${candidate_secret_name}" ]]; then
    candidate_secret_name="$("${kube_client}" get secret \
      --namespace "${NAMESPACE}" \
      --output jsonpath='{range .items[*]}{.metadata.name}{"\t"}{.type}{"\n"}{end}' 2>/dev/null \
      | awk '$2=="kubernetes.io/basic-auth" { print $1; exit }' || true)"
  fi

  if [[ -n "${candidate_secret_name}" ]]; then
    echo "Configured Git source secret '${source_secret_name}' was not found in namespace '${NAMESPACE}'."
    echo "Using discovered Git source secret '${candidate_secret_name}' in namespace '${NAMESPACE}'."
    GIT_SOURCE_SECRET_NAME="${candidate_secret_name}"
    return
  fi

  if ! "${kube_client}" get namespace "${source_namespace}" >/dev/null 2>&1; then
    if "${kube_client}" get secret "${source_namespace}" --namespace "${NAMESPACE}" >/dev/null 2>&1; then
      echo "Namespace '${source_namespace}' not found, but secret '${source_namespace}' exists in '${NAMESPACE}'."
      echo "Assuming the intended Git source secret name is '${source_namespace}'."
      GIT_SOURCE_SECRET_NAME="${source_namespace}"
      return
    fi

    discovered_namespace="$("${kube_client}" get secret "${source_secret_name}" --all-namespaces --output jsonpath='{range .items[*]}{.metadata.namespace}{"\n"}{end}' 2>/dev/null | head -n1 || true)"
    if [[ -n "${discovered_namespace}" ]]; then
      echo "Namespace '${source_namespace}' not found. Using discovered namespace '${discovered_namespace}' for secret '${source_secret_name}'."
      source_namespace="${discovered_namespace}"
    else
      if [[ "${REQUIRE_GIT_SOURCE_SECRET}" == "true" ]]; then
        echo "ERROR: Git source secret '${source_secret_name}' not found in namespace '${NAMESPACE}', and source namespace '${source_namespace}' does not exist." >&2
        echo "Hint: set GIT_SOURCE_SECRET_NAME and GIT_SOURCE_SECRET_NAMESPACE explicitly for your cluster." >&2
        return 1
      fi

      echo "WARNING: Git source secret not found; continuing with BuildConfig sourceSecret disabled." >&2
      echo "Set REQUIRE_GIT_SOURCE_SECRET=true to fail fast instead." >&2
      BUILD_SOURCE_SECRET_ENABLED="false"
      return
    fi
  fi

  if [[ "${source_namespace}" == "${NAMESPACE}" ]]; then
    if "${kube_client}" get secret "${source_secret_name}" --namespace "${NAMESPACE}" >/dev/null 2>&1; then
      echo "Using existing Git source secret '${source_secret_name}' in namespace '${NAMESPACE}'."
      GIT_SOURCE_SECRET_NAME="${source_secret_name}"
      return
    fi
  fi

  echo "Copying Git source secret '${source_secret_name}' from namespace '${source_namespace}' to '${NAMESPACE}'."
  "${kube_client}" get secret "${source_secret_name}" --namespace "${source_namespace}" --output yaml \
    | sed \
      -e "s/^  namespace: .*/  namespace: ${NAMESPACE}/" \
      -e '/^  resourceVersion:/d' \
      -e '/^  uid:/d' \
      -e '/^  creationTimestamp:/d' \
      -e '/^  managedFields:/,$d' \
    | "${kube_client}" apply --namespace "${NAMESPACE}" --filename -

  GIT_SOURCE_SECRET_NAME="${source_secret_name}"
}

KUBE_CLIENT="$(detect_kube_client || true)"

declare -a APPLICATION_HELM_ARGS_ARRAY=("$@")

if [[ -n "${APPLICATION_HELM_ARGS}" ]]; then
  read -r -a APPLICATION_HELM_EXTRA_ARGS_ARRAY <<< "${APPLICATION_HELM_ARGS}"
  APPLICATION_HELM_ARGS_ARRAY+=("${APPLICATION_HELM_EXTRA_ARGS_ARRAY[@]}")
fi

if ! command -v helm >/dev/null 2>&1; then
  echo "ERROR: helm command not found in PATH." >&2
  exit 1
fi

check_cluster_access "${KUBE_CLIENT}"

if [[ "${INSTALL_APPLICATION}" == "true" && -n "${KUBE_CLIENT}" ]]; then
  "${KUBE_CLIENT}" create namespace "${NAMESPACE}" >/dev/null 2>&1 || true
  copy_git_source_secret "${KUBE_CLIENT}"
fi

if [[ "${INSTALL_APPLICATION}" == "true" ]]; then
  BASE_APPLICATION_HELM_ARGS=(
    --namespace "${NAMESPACE}"
    --create-namespace
    --set "buildConfig.sourceSecret.enabled=${BUILD_SOURCE_SECRET_ENABLED}"
  )

  if [[ "${BUILD_SOURCE_SECRET_ENABLED}" == "true" ]]; then
    BASE_APPLICATION_HELM_ARGS+=(--set-string "buildConfig.sourceSecret.name=${GIT_SOURCE_SECRET_NAME}")
  fi

  BASE_APPLICATION_HELM_ARGS+=("${APPLICATION_HELM_ARGS_ARRAY[@]}")
  ensure_settings_key "${KUBE_CLIENT}" "${BASE_APPLICATION_HELM_ARGS[@]}"

  statefulset_exists=""
  previous_image_id=""
  if [[ -n "${KUBE_CLIENT}" ]]; then
    statefulset_exists="$("${KUBE_CLIENT}" get statefulset \
      --namespace "${NAMESPACE}" \
      --selector "app.kubernetes.io/instance=${APPLICATION_RELEASE_NAME}" \
      --output 'jsonpath={.items[0].metadata.name}' 2>/dev/null || true)"
    if [[ -z "${statefulset_exists}" ]]; then
      statefulset_exists="$("${KUBE_CLIENT}" get statefulset "${APPLICATION_RELEASE_NAME}" \
        --namespace "${NAMESPACE}" \
        --output 'jsonpath={.metadata.name}' 2>/dev/null || true)"
    fi
    previous_image_id="$(get_application_image_id "${KUBE_CLIENT}")"
  fi

  if [[ "${KUBE_CLIENT}" == "oc" ]]; then
    if [[ -z "${statefulset_exists}" ]]; then
      echo "StatefulSet does not exist yet. Deploying build resources (BuildConfig, ImageStream) before building."
      helm upgrade --install "${APPLICATION_RELEASE_NAME}" "${APPLICATION_CHART_PATH}" \
        "${BASE_APPLICATION_HELM_ARGS[@]}" \
        --set "statefulSet.enabled=false"
    else
      echo "Existing StatefulSet found ('${statefulset_exists}'). Updating build resources while keeping workload active."
      helm upgrade --install "${APPLICATION_RELEASE_NAME}" "${APPLICATION_CHART_PATH}" \
        "${BASE_APPLICATION_HELM_ARGS[@]}" \
        --set "statefulSet.enabled=true"
    fi

    start_application_build "${KUBE_CLIENT}"
    new_image_id="$(get_application_image_id "${KUBE_CLIENT}")"
  else
    new_image_id="${previous_image_id}"
  fi

  echo "Deploying application workload (StatefulSet, Service, etc.)."
  helm upgrade --install "${APPLICATION_RELEASE_NAME}" "${APPLICATION_CHART_PATH}" \
    "${BASE_APPLICATION_HELM_ARGS[@]}" \
    --set "statefulSet.enabled=true"

  if [[ -n "${KUBE_CLIENT}" ]]; then
    if [[ -n "${previous_image_id}" && -n "${new_image_id}" && "${previous_image_id}" != "${new_image_id}" ]]; then
      echo "New image version detected (${previous_image_id} -> ${new_image_id})."
      restart_application_workload "${KUBE_CLIENT}"
    fi

    wait_for_application_rollout "${KUBE_CLIENT}"
  fi
fi

if [[ "${RUN_POST_INSTALL_CLEANUP}" == "true" ]]; then
  "${REPO_ROOT}/post-install-cleanup.sh" "${NAMESPACE}"
fi
