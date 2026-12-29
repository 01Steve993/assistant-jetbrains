from data.audit import audit_tag


def event(name):
    return audit_tag(name)
