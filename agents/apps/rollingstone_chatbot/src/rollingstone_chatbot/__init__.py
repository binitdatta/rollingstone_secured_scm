"""Rollingstone chatbot application. Reserved: no features until G2 and G19 close.

Implements: DEV-11; FEDRAMP §6 "Runtime"; FEDRAMP §18; WMS §23 "AI assistant"
"""

__implements__ = 'DEV-11; FEDRAMP §6 "Runtime"; FEDRAMP §18; WMS §23 "AI assistant"'


class ChatbotDisabledError(RuntimeError):
    """Raised when anything tries to start the reserved chatbot."""


def create_app():
    """Fail closed: the chatbot has no features until G2 and G19 close (DEV-11; ADR-0001 §4)."""
    raise ChatbotDisabledError("rollingstone_chatbot is reserved in Phase 2 (G2, G19); it cannot be started")
