from data.pricing import shipping_fee


def total_due(subtotal):
    return subtotal + shipping_fee(subtotal)
