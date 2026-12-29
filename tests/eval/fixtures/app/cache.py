from data.expiry import still_valid, ttl_seconds


def lookup(now, created, minutes, value):
    if still_valid(now, created + ttl_seconds(minutes)):
        return value
    return None
