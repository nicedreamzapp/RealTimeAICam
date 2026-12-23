import numpy as np
from functools import lru_cache
@lru_cache(maxsize=None)
def weights(L, n):
    s = L / n; W = np.zeros((n, L), dtype=np.float32)
    for i in range(n):
        a, b = i * s, (i + 1) * s
        for j in range(int(np.floor(a)), min(L, int(np.ceil(b)))):
            W[i, j] = (min(b, j + 1) - max(a, j)) / s
    return W
def area_resize(a, n=160):   # a: HxWx3 float 0..1
    Wy = weights(a.shape[0], n); Wx = weights(a.shape[1], n)
    return np.stack([Wy @ a[:, :, c] @ Wx.T for c in range(3)], axis=-1)
