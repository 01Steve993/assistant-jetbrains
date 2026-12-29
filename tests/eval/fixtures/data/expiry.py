def still_valid(now, expires):
    return now <= expires


def ttl_seconds(minutes):
    return minutes * 100
