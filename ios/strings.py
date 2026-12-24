#!/usr/bin/env python3
"""The interface's texts for iOS: the Android app's own, plus the few below."""
import pathlib
import re
import xml.etree.ElementTree as xml

ios = pathlib.Path(__file__).resolve().parent
android = ios.parent / "android/app/src/main/res"
OWN = {
    "en": {
        "server_invalid": "This is not an address",
        "server_phone": "Use this phone",
        "update_download": "Download the latest version",
        "companion_save": "Save service",
        "companion_hint": "Optional: a computer with stremio-subgen, to watch together and to share the intros it knows.",
    },
    "pt": {
        "server_invalid": "Isso não é um endereço",
        "server_phone": "Usar este celular",
        "update_download": "Baixar a última versão",
        "companion_save": "Salvar serviço",
        "companion_hint": "Opcional: um computador com o stremio-subgen, para assistir juntos e aproveitar as aberturas que ele conhece.",
    },
}


def text(value):
    value = value.replace("\\'", "'").replace('\\"', '"').replace("\\n", "\n").replace("\\@", "@")
    value = re.sub(r"%(\d+\$)?s", lambda m: f"%{m[1] or ''}@", value)
    return re.sub(r"%(\d+\$)?d", lambda m: f"%{m[1] or ''}ld", value)


for language, folder in {"en": "values", "pt": "values-pt"}.items():
    found = {e.get("name"): text("".join(e.itertext())) for e in xml.parse(android / folder / "strings.xml").getroot().iter("string")}
    found.update(OWN[language])
    lines = ['"%s" = "%s";' % (k, v.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n")) for k, v in found.items()]
    out = ios / "StremioFork" / f"{language}.lproj"
    out.mkdir(exist_ok=True)
    (out / "Localizable.strings").write_text("\n".join(lines) + "\n", encoding="utf-8")
