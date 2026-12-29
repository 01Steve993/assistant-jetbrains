from data.catalog import available, needs_restock, total_price


def cart(stock, pending, price, quantity):
    remaining = available(stock, pending)
    return total_price(price, quantity), needs_restock(remaining)
