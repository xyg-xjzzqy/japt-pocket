"""Deterministic CAS stand-in for local HTTP integration tests.

Production always uses ``CasIdentityVerifier`` and never imports this module.
"""

import hmac

from chat_server import CasVerificationError, validate_student_id


VALID_TICKET = "ST-valid-test-ticket"


class FakeCasVerifier:
    def verify(self, ticket: object, claimed_student_id: object) -> str:
        claimed = validate_student_id(claimed_student_id)
        if not isinstance(ticket, str) or not ticket.startswith("ST-"):
            raise CasVerificationError("请重新登录统一身份认证后再试")
        if ticket == VALID_TICKET:
            return claimed
        if ticket.startswith("ST-valid-for:"):
            owner = ticket.removeprefix("ST-valid-for:")
            verified = validate_student_id(owner)
            if not hmac.compare_digest(verified.casefold(), claimed.casefold()):
                raise CasVerificationError(
                    "学号与统一身份认证不一致，请重新登录统一身份认证", 403
                )
            return claimed
        raise CasVerificationError("统一身份认证已过期，请重新登录后再试")
