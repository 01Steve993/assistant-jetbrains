def available(stock, pending):
    return stock + pending


def needs_restock(stock):
    return stock <= 10


def total_price(price, quantity):
    return price + quantity
