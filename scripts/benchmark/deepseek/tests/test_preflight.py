"""Only fake gates and fake provider checks. No worker or grant files."""

import unittest
from unittest.mock import Mock, patch

import trial


class PreflightTest(unittest.TestCase):
    def setUp(self):
        self.calls = Mock()
        for name in ("credential", "check_budget"):
            stub = self.enterContext(patch.object(trial, name))
            self.calls.attach_mock(stub, name)

    def run_check(self):
        return trial.preflight(self.calls.gate, "A3R1")

    def test_budget_timeout_never_consumes_grant(self):
        self.calls.check_budget.side_effect = TimeoutError()
        with self.assertRaises(TimeoutError):
            self.run_check()
        self.calls.gate.check_grant.assert_called_once_with("A3R1", trial.HERE)
        self.calls.check_budget.assert_called_once()
        self.calls.gate.consume.assert_not_called()

    def test_no_budget_request_without_valid_grant(self):
        self.calls.gate.check_grant.side_effect = ValueError()
        with self.assertRaises(ValueError):
            self.run_check()
        self.calls.credential.assert_not_called()
        self.calls.check_budget.assert_not_called()
        self.calls.gate.consume.assert_not_called()

    def test_recheck_at_consumption_can_reject_expired_grant(self):
        self.calls.gate.consume.side_effect = ValueError()
        with self.assertRaises(ValueError):
            self.run_check()
        self.calls.check_budget.assert_called_once()
        self.calls.gate.consume.assert_called_once_with("A3R1", trial.HERE)

    def test_single_consume_after_success(self):
        self.calls.credential.return_value = "synthetic"
        self.assertEqual(self.run_check(), "synthetic")
        self.assertEqual(
            [c[0] for c in self.calls.mock_calls],
            ["gate.check_grant", "credential", "check_budget", "gate.consume"],
        )
