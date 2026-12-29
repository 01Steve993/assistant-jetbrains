from data.accounts import login_allowed, normalize_email


def principal(address, attempts):
    if login_allowed(attempts):
        return normalize_email(address)
    return None
