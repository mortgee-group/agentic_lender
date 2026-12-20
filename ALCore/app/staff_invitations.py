"""Validate staff invitations for demonstration."""

from hmac import compare_digest

from fastapi import HTTPException
from pydantic import SecretStr

from app.models import UserRole


# Fixed invitation codes for demonstration purposes only.
STAFF_INVITATION_CODES = {
    UserRole.BROKER: "broker_code",
    UserRole.UNDERWRITER: "underwriter_code",
}


def resolve_registration_role(
    requested_role: UserRole,
    invitation_code: SecretStr | None,
) -> UserRole:

    supplied_code = (
        invitation_code.get_secret_value()
        if invitation_code is not None
        else ""
    )

    # Borrower registration does not require an invitation.
    if requested_role == UserRole.BORROWER:
        if supplied_code:
            raise HTTPException(
                status_code=403,
                detail="Staff invitation cannot be used for borrower registration",
            )

        return UserRole.BORROWER

    if not supplied_code:
        raise HTTPException(
            status_code=403,
            detail="Self-registration is restricted to borrowers",
        )

    expected_code = STAFF_INVITATION_CODES.get(requested_role)

    if expected_code is None or not compare_digest(
        supplied_code.encode("utf-8"),
        expected_code.encode("utf-8"),
    ):
        raise HTTPException(
            status_code=403,
            detail="Invalid staff invitation",
        )

    return requested_role