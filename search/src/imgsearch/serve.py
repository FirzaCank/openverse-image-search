"""Start Streamlit after the heavy imports, so the first visitor does not wait for them."""

import importlib
import sys

from streamlit.web import cli

# torch and CLIP take about 5 seconds to import on 2 CPUs
PRELOAD = ("pymilvus", "imgsearch.embedder")
STREAMLIT_ARGS = [
    "run",
    "src/imgsearch/app.py",
    "--server.address=0.0.0.0",
    "--server.port=8501",
    "--browser.gatherUsageStats=false",
]


def main() -> None:
    for name in PRELOAD:
        importlib.import_module(name)
    sys.argv = ["streamlit", *STREAMLIT_ARGS]
    cli.main()


if __name__ == "__main__":
    main()
