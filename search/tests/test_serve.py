import sys
from types import SimpleNamespace

from imgsearch import serve


def test_main_preloads_libraries_before_starting_streamlit(monkeypatch):
    events = []
    fake_importlib = SimpleNamespace(import_module=lambda name: events.append(("import", name)))
    # replace the module name inside serve only, not the real importlib
    monkeypatch.setattr(serve, "importlib", fake_importlib)
    monkeypatch.setattr(serve.cli, "main", lambda: events.append(("start", list(sys.argv))))

    serve.main()

    assert events == [
        ("import", "pymilvus"),
        ("import", "imgsearch.embedder"),
        ("start", ["streamlit", *serve.STREAMLIT_ARGS]),
    ]
