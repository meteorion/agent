from servicedesk.config import Settings
from servicedesk.llm.row_client import RowLLMClient

async def test_chat_returns_text_usage_and_cost(base_url: str) -> None:
    settings = Settings(app_env="test", llm_base_url=base_url)
    async with RowLLMClient(settings) as client:
        result = await client.chat([{"role": "user", "content": "你好"}])

    assert result.usage.total_tokens > 0
    assert result.cost_cny > 0
    