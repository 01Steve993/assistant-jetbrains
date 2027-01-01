#!/usr/bin/env bash
# macOS Finder entry point. Credentials are read by Python getpass, never by this shell.
set -u
cd "$(dirname "$0")/.." || exit 1
printf '%s\n' 'CodeTwill · 合成工程评测' '1  只查模型和价格（不调用推理）' '2  小样本（定位、改名、修错、写测试，每题最多 3 轮）' '3  基础卷 36 题（每题最多 6 轮）' '4  基础卷离线回放（无需密钥）' '5  验证 OpenRouter 模型（最多 6 次合成短请求，可能计费）' '6  同包风格与复杂检索 16 题' '7  Java 工程卷 12 题'
read -r -p '选择操作，回车取消 > ' mode
case "$mode" in
    1) set -- --list-models ;;
    2) set -- --case locate --case rename --case boundary --case test --max-rounds 3 ;;
    3) set -- ;;
    4) exec ./scripts/eval.sh ;;
    5)
        unset CODETWILL_EVAL_KEY
        read -r -p '输入模型 ID，逗号分隔，回车自动选择，Ctrl+C 取消 > ' ids
        set -- --live openrouter --verify-models
        if [[ -n "$ids" ]]; then set -- "$@" --model "$ids"; fi
        exec ./scripts/eval.sh "$@" ;;
    6) set -- --suite context ;;
    7) set -- --suite engineering ;;
    *) exit 0 ;;
esac
printf '%s\n' '1  阿里云百炼（北京通用 API Key）' '2  OpenRouter' '3  DeepSeek' '4  OpenAI' '5  本机 Ollama'
read -r -p '选择服务，回车取消 > ' choice
case "$choice" in
    1) provider=bailian ;;
    2) provider=openrouter ;;
    3) provider=deepseek ;;
    4) provider=openai ;;
    5) provider=ollama ;;
    *) exit 0 ;;
esac
if [[ "$mode" != 1 ]]; then
    echo '将仅使用合成代码，真实请求可能产生费用。云端模型选定后输入整批预算，留空可取消。'
fi
unset CODETWILL_EVAL_KEY
exec ./scripts/eval.sh --live "$provider" "$@"
