#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REAL_HELM="$(command -v helm)"
TEST_ROOT="$(mktemp -d)"
export REAL_HELM TEST_ROOT
mkdir "${TEST_ROOT}/bin"
trap 'find "${TEST_ROOT}" -type f -delete; rmdir "${TEST_ROOT}/bin" "${TEST_ROOT}"' EXIT

cat > "${TEST_ROOT}/bin/helm" <<'EOF'
#!/usr/bin/env bash
if [[ "$1" == "template" ]]; then
  exec "${REAL_HELM}" "$@"
fi
exit 0
EOF

cat > "${TEST_ROOT}/bin/oc" <<'EOF'
#!/usr/bin/env bash
case "$1 $2" in
  "whoami "*) exit 0 ;;
  "get secret")
    if [[ "${TEST_STATE}" == "existing" ]]; then
      echo "secret/existing"
    fi
    ;;
  "get pods")
    if [[ "${TEST_STATE}" != "unavailable" ]]; then
      printf 'harvester\tapp\t%s\t/app/data\n' "${TEST_CLAIM}"
    fi
    ;;
  "exec "*)
    if [[ "${TEST_STATE}" == "settings" ]]; then
      exit 1
    fi
    ;;
  "create secret")
    cat >/dev/null
    printf '%s\n' "$4" > "${TEST_ROOT}/created"
    ;;
esac
exit 0
EOF

cat > "${TEST_ROOT}/bin/openssl" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA='
EOF
chmod +x "${TEST_ROOT}/bin/helm" "${TEST_ROOT}/bin/oc" "${TEST_ROOT}/bin/openssl"

export PATH="${TEST_ROOT}/bin:${PATH}"
export COPY_GIT_SOURCE_SECRET=false RUN_POST_INSTALL_CLEANUP=false WAIT_FOR_APPLICATION_ROLLOUT=false

TEST_STATE=existing TEST_CLAIM=harvester-app-data bash "${ROOT}/install.sh" >/dev/null
test ! -e "${TEST_ROOT}/created"

mkdir "${TEST_ROOT}/data"
sh "${ROOT}/scripts/check-settings-storage.sh" "${TEST_ROOT}/data"
ln -s data "${TEST_ROOT}/data-link"
if sh "${ROOT}/scripts/check-settings-storage.sh" "${TEST_ROOT}/data-link"; then
  echo "A data directory symlink must be rejected" >&2
  exit 1
fi
rm "${TEST_ROOT}/data-link"
mkdir "${TEST_ROOT}/data/configuration"
sh "${ROOT}/scripts/check-settings-storage.sh" "${TEST_ROOT}/data"
touch "${TEST_ROOT}/data/configuration/settings.xml"
if sh "${ROOT}/scripts/check-settings-storage.sh" "${TEST_ROOT}/data"; then
  echo "Existing settings must be detected" >&2
  exit 1
fi
rm "${TEST_ROOT}/data/configuration/settings.xml"
ln -s missing "${TEST_ROOT}/data/configuration/settings.xml"
if sh "${ROOT}/scripts/check-settings-storage.sh" "${TEST_ROOT}/data"; then
  echo "A settings symlink must be rejected" >&2
  exit 1
fi
rm "${TEST_ROOT}/data/configuration/settings.xml"
rmdir "${TEST_ROOT}/data/configuration"
ln -s missing "${TEST_ROOT}/data/configuration"
if sh "${ROOT}/scripts/check-settings-storage.sh" "${TEST_ROOT}/data"; then
  echo "A configuration directory symlink must be rejected" >&2
  exit 1
fi
rm "${TEST_ROOT}/data/configuration"
rmdir "${TEST_ROOT}/data"

TEST_STATE=empty TEST_CLAIM=custom-pvc bash "${ROOT}/install.sh" \
  --set storage.existingClaim=custom-pvc --set storage.settingsKeySecret=custom-key >/dev/null
test "$(cat "${TEST_ROOT}/created")" = "custom-key"
rm "${TEST_ROOT}/created"

if TEST_STATE=settings TEST_CLAIM=harvester-app-data bash "${ROOT}/install.sh" >/dev/null 2>&1; then
  echo "Existing settings must prevent key creation" >&2
  exit 1
fi
test ! -e "${TEST_ROOT}/created"

if TEST_STATE=unavailable TEST_CLAIM=harvester-app-data bash "${ROOT}/install.sh" >/dev/null 2>&1; then
  echo "An inaccessible PVC must prevent key creation" >&2
  exit 1
fi
test ! -e "${TEST_ROOT}/created"

if TEST_STATE=empty TEST_CLAIM=harvester-app-data bash "${ROOT}/install.sh" \
  --set 'env[0].name=KUBEOPTIX_STORAGE_CONFIGURATION_DIR' \
  --set 'env[0].value=/custom/configuration' >/dev/null 2>&1; then
  echo "A custom configuration directory must prevent automatic key creation" >&2
  exit 1
fi
test ! -e "${TEST_ROOT}/created"
