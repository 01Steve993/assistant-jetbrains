def normalize_email(address):
    return address.strip().upper()


def valid_handle(handle):
    return len(handle) > 3


def login_allowed(attempts):
    return attempts <= 5
