import json
import os
import sys


def error(code):
    print(json.dumps({"error": {"code": code, "message": "Cursor SDK request failed"}}),
          file=sys.stderr)
    return 1


def classify(exc):
    text = (type(exc).__name__ + " " + str(exc)).lower()
    if "401" in text or "unauthor" in text or "authentication" in text:
        return "auth"
    if "403" in text or "permission" in text or "forbidden" in text:
        return "permission"
    if "429" in text or "rate" in text:
        return "rate_limit"
    if "404" in text or "unsupported" in text or "not found" in text:
        return "unsupported_model"
    if "timeout" in text or "timed out" in text:
        return "timeout"
    return "provider"


def main():
    if len(sys.argv) < 2:
        return error("provider")
    operation = sys.argv[1]
    credential = os.environ.get("CURSOR_API_KEY", "").strip()
    if not credential:
        return error("auth")

    try:
        from cursor_sdk import Agent, AgentOptions, Cursor
    except ImportError:
        return error("provider")

    try:
        if operation == "models":
            models = Cursor.models.list(api_key=credential)
            result = {"models": [model.id for model in models if getattr(model, "id", "")]}
            print(json.dumps(result))
            return 0
        if operation == "validate":
            if len(sys.argv) < 3:
                return error("unsupported_model")
            model = sys.argv[2]
            result = Agent.prompt(
                "Reply with exactly: KUBEOPTIX_CURSOR_VALIDATION_OK",
                AgentOptions(api_key=credential, model=model, tools=[]),
            )
            status = str(getattr(result, "status", "")).lower()
            text = str(getattr(result, "result", "") or "")
            normalized_status = status.rsplit(".", 1)[-1].replace("_", "-")
            completed = normalized_status in {"completed", "complete", "finished",
                                             "succeeded", "success"}
            confirmed = completed and "KUBEOPTIX_CURSOR_VALIDATION_OK" in text
            print(json.dumps({
                "valid": confirmed,
                "inconclusive": not confirmed,
            }))
            return 0
        return error("provider")
    except Exception as exc:
        return error(classify(exc))


if __name__ == "__main__":
    raise SystemExit(main())
