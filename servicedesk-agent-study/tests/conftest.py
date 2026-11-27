import pytest

from servicedesk.config import Settings
from servicedesk.logging_setup import configure_logging

configure_logging(level="DEBUG")


@pytest.fixture
def base_url() -> str:
    return Settings().llm_base_url
