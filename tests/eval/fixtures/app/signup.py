from data.accounts import normalize_email, valid_handle


def signup(address, handle):
    if not valid_handle(handle):
        return None
    return normalize_email(address)
