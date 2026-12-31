import numpy as np


def route(p):
    """The router has three destinations today. An off-topic message goes to PROJECT_QA there."""
    p = np.asarray(p, dtype=object)
    return np.where(p == "OUT_OF_SCOPE", "PROJECT_QA", p)
