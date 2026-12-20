"""Validate private staff invitations for the development environment."""

import hmac
import os

from fastapi import HTTPException
from pydantic import SecretStr

from app.models import UserRole


STAFF_INVITATION_SETTINGS = {
    UserRole.BROKER: "BROKER_INVITATION_CODE",
    UserRole.UNDERWRITER: "UNDERWRITER_INVITATION_CODE",
}


def resolve_registration_role(
    requested_role: UserRole,
    invitation_code: SecretStr | None,
) -> UserRole:
    """Assign a registration role using trusted server configuration."""

    supplied_code = (
        invitation_code.get_secret_value()
        if invitation_code is not None
        else ""
    )

    # Existing borrower registration does not require an invitation.
    if requested_role == UserRole.BORROWER:
        if supplied_code:
            raise HTTPException(
                status_code=403,
                detail="Staff invitation cannot be used for borrower registration",
            )

        return UserRole.BORROWER

    # Staff registration requires an explicitly supplied invitation.
    if not supplied_code:
        raise HTTPException(
            status_code=403,
            detail="Self-registration is restricted to borrowers",
        )

    setting = STAFF_INVITATION_SETTINGS.get(requested_role)

    if setting is None:
        raise HTTPException(
            status_code=403,
            detail="Invalid staff invitation",
        )

    expected_code = os.getenv(setting, "")

    broker_code = os.getenv("BROKER_INVITATION_CODE", "")
    underwriter_code = os.getenv("UNDERWRITER_INVITATION_CODE", "")

    # Fail closed if configuration is missing, weak or ambiguous.
    if (
        len(expected_code) < 32
        or broker_code == underwriter_code
        or len(supplied_code) > 256
    ):
        raise HTTPException(
            status_code=403,
            detail="Invalid staff invitation",
        )

    if not hmac.compare_digest(
        supplied_code.encode("utf-8"),
        expected_code.encode("utf-8"),
    ):
        raise HTTPException(
            status_code=403,
            detail="Invalid staff invitation",
        )

    return requested_role