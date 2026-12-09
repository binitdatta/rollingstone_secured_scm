"""The reserved chatbot fails closed until G2 and G19 close (DEV-11; ADR-0001 §4)."""

import pytest
from rollingstone_chatbot import ChatbotDisabledError, create_app


def test_chatbot_cannot_be_started_in_phase_2():
    with pytest.raises(ChatbotDisabledError):
        create_app()
