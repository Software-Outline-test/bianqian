"""Run with python -m tools.list_models; query metadata without model inference."""
import argparse
import asyncio
import json
from app.config import load_config
from app.models import ModelCatalog, models_url
from app.providers import GatewayError


def main():
    parser = argparse.ArgumentParser(description="使用 .env 中的 DeepSeek Key 查询模型列表，不发送生成请求")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args()
    config = load_config()
    key = config.get("AI_MODEL_API_KEY", "")
    if not key:
        print("请先在 server/.env 的 AI_MODEL_API_KEY= 后填写 DeepSeek API Key。")
        return 2
    try:
        endpoint = config.get("AI_MODELS_URL", "") or models_url(
            config.get("AI_MODEL_URL", "https://api.deepseek.com/chat/completions"))
        models = asyncio.run(ModelCatalog(endpoint, key).list())
    except GatewayError as error:
        print("模型列表查询失败：" + error.code)
        return 1
    except Exception:
        print("模型列表查询失败，请检查网络及接口配置。")
        return 1
    if args.json:
        print(json.dumps({"object": "list", "data": [model.public() for model in models]}, ensure_ascii=False))
    elif not models:
        print("厂商返回的模型列表为空。")
    else:
        for model in models:
            print(f"{model.id}\t{model.name}\t{'可选择' if model.selectable else '不支持文字处理'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
