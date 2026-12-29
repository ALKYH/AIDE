"""Generate the compatibility asset for the Android 3.1 downloadable engine."""
import json
from pathlib import Path
import subprocess
import sys

from build_codex import REV, ROOT

FIELDS = """
slug display_name default_reasoning_level supported_reasoning_levels shell_type
visibility supported_in_api priority support_verbosity default_verbosity
truncation_policy context_window max_context_window auto_compact_token_limit
default_reasoning_summary experimental_supported_tools input_modalities
supports_reasoning_summary_parameter supports_image_detail_original
""".split()


def generate(checkout: Path):
    # Read only the pinned model metadata, never the desktop instruction templates.
    raw = subprocess.check_output(
        ["git", "show", f"{REV}:codex-rs/models-manager/models.json"], cwd=checkout)
    rows = []
    for model in json.loads(raw)["models"]:
        direct = {k: model[k] for k in FIELDS if k in model}
        direct["tool_mode"] = "direct"
        direct["base_instructions"] = (
            "You are AIDE on Android. Use the provided tools directly and respect the user approval policy.")
        rows.append(json.dumps(direct, separators=(",", ":")))
    out = ROOT / "app/src/main/assets/codex-direct-models.json"
    out.write_text('{"models":[\n' + ",\n".join(rows) + '\n]}\n', encoding="utf-8", newline="\n")


if __name__ == "__main__":
    generate(Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "native/build/upstream")
