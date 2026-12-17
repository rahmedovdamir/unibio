"""Проверка разрешимости локальных ссылок в REST-контрактах UniBio."""
import json
from pathlib import Path


def check_node(node, document):
    if isinstance(node, dict):
        if "$ref" in node:
            pointer = node["$ref"]
            if not isinstance(pointer, str) or not pointer.startswith("#/"):
                raise ValueError(f"Недопустимая ссылка OpenAPI: {pointer!r}")
            target = document
            for part in pointer[2:].split("/"):
                target = target[part.replace("~1", "/").replace("~0", "~")]
        for value in node.values():
            check_node(value, document)
    elif isinstance(node, list):
        for value in node:
            check_node(value, document)


def main():
    directory = Path(__file__).resolve().parents[1] / "contracts" / "openapi"
    files = sorted(directory.glob("*.json"))
    if not files:
        raise ValueError("Нет OpenAPI-контрактов")
    for path in files:
        contract = json.loads(path.read_text(encoding="utf-8"))
        if contract.get("openapi") != "3.1.0" or not contract.get("paths"):
            raise ValueError(f"Неполный контракт: {path.name}")
        check_node(contract, contract)
        print(f"PASS: {path.name}")


if __name__ == "__main__":
    main()
