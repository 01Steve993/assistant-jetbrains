"""Routing corpus. Only selected source trees and user context may reach the IDE."""
from routing.bank import cases, sources, oracles
from routing import questions, retrieval, fixes, styles, refactors, recovery, blind  # populate the bank

dependencies = {"app": ["data"], "data": []}
