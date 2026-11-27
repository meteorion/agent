from dataclasses import Field
from functools import lru_cache
from operator import gt
from typing import Literal

from pydantic import SecretStr, field_validator, Field
from pydantic_settings import BaseSettings, SettingsConfigDict

class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
        case_sensitive=False,
    )

    app_env: Literal["dev", "test", "prod"]
    log_level: str = "INFO"

    llm_base_url: str = "https://api.openai.com/v1"
    llm_model: str = "gpt-4.1-mini"
    llm_api_key: SecretStr | None = None

    request_timeout_s: float = Field(default=30.0, gt=0, le=120)

    @field_validator("llm_api_key")
    @classmethod
    def _blank_string_to_none(cls, value: object) -> object:
        if isinstance(value, str) and not value.strip():
            return None
        return value

    @property
    def has_llm_key(self) -> bool:
        return self.llm_api_key is not None

@lru_cache
def get_settings() -> Settings:
        return Settings()
