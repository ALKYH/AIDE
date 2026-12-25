"""Small numeric routines for the AIDE MicroPython sandbox."""
from math import sqrt


class StatisticsError(ValueError):
    pass


def mean(data):
    total = 0
    count = 0
    for x in data:
        total += x
        count += 1
    if not count:
        raise StatisticsError('empty sample')
    return total / count


def median(data):
    values = sorted(data)
    if not values:
        raise StatisticsError('empty sample')
    mid = len(values) // 2
    if len(values) % 2:
        return values[mid]
    return (values[mid - 1] + values[mid]) / 2


def _var(data, ddof, center):
    count = 0
    acc = 0
    avg = 0
    for x in data:
        count += 1
        if center is None:
            d = x - avg
            avg += d / count
            acc += d * (x - avg)
        else:
            acc += (x - center) ** 2
    if count <= ddof:
        raise StatisticsError('sample too small')
    return acc / (count - ddof)


def variance(data, xbar=None):
    return _var(data, 1, xbar)


def pvariance(data, mu=None):
    return _var(data, 0, mu)


def stdev(data, xbar=None):
    return sqrt(variance(data, xbar))


def pstdev(data, mu=None):
    return sqrt(pvariance(data, mu))
