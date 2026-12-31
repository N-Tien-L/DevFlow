import zlib

import numpy as np
import torch
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.naive_bayes import MultinomialNB
from sklearn.pipeline import make_pipeline, make_union
from sklearn.svm import LinearSVC
from torch import nn

from common import LABELS, fold

torch.set_num_threads(1)


def words(**kw):
    return TfidfVectorizer(preprocessor=fold, token_pattern=r"[\w#-]+", ngram_range=(1, 2), sublinear_tf=True, **kw)


def chars():
    return TfidfVectorizer(preprocessor=fold, analyzer="char_wb", ngram_range=(2, 5), sublinear_tf=True, min_df=2)


class Torch:
    """Common training loop: AdamW, label smoothing, fixed number of epochs (no peeking at a test set)."""

    def __init__(self, net, encode, epochs, lr, seed=0):
        self.make, self.encode, self.epochs, self.lr, self.seed = net, encode, epochs, lr, seed

    def fit(self, texts, labels):
        torch.manual_seed(self.seed)
        rng = np.random.default_rng(self.seed)
        self.net = self.make()
        x, y = self.encode(texts), torch.tensor([LABELS.index(v) for v in labels])
        weight = len(y) / (len(LABELS) * torch.bincount(y).float())
        loss_fn = nn.CrossEntropyLoss(weight=weight, label_smoothing=.05)
        steps = self.epochs * (len(y) // 64 + 1)
        opt = torch.optim.AdamW(self.net.parameters(), lr=self.lr, weight_decay=.01)
        sched = torch.optim.lr_scheduler.OneCycleLR(opt, self.lr, total_steps=steps)
        self.net.train()
        for _ in range(self.epochs):
            for idx in np.array_split(rng.permutation(len(y)), len(y) // 64 + 1):
                opt.zero_grad()
                loss_fn(self.net(x[idx]), y[idx]).backward()
                opt.step()
                sched.step()
        self.net.eval()
        return self

    @torch.no_grad()
    def predict_proba(self, texts):
        return self.net(self.encode(texts)).softmax(-1).numpy()

    def predict(self, texts):
        return np.array(LABELS)[self.predict_proba(texts).argmax(1)]

    def size(self):
        return sum(p.numel() for p in self.net.parameters())


BUCKETS, MAX_GRAMS, MAX_CHARS = 1 << 15, 160, 120
ALPHABET = {c: i + 2 for i, c in enumerate("abcdefghijklmnopqrstuvwxyz0123456789 ?!.,:;#-+'\"/()")}


def hashed(texts):
    """fastText features: words, word bigrams and character 3-5 grams, hashed into buckets."""
    out = np.zeros((len(texts), MAX_GRAMS), dtype=np.int64)
    for row, text in enumerate(texts):
        tokens = fold(text).split()
        grams = tokens + [f"{a}_{b}" for a, b in zip(tokens, tokens[1:])]
        for token in tokens:
            t = f"<{token}>"
            grams += [t[i:i + n] for n in (3, 4, 5) for i in range(len(t) - n + 1)]
        ids = [zlib.crc32(g.encode()) % (BUCKETS - 1) + 1 for g in grams[:MAX_GRAMS]]
        out[row, :len(ids)] = ids
    return torch.from_numpy(out)


def char_ids(texts):
    out = np.zeros((len(texts), MAX_CHARS), dtype=np.int64)
    for row, text in enumerate(texts):
        ids = [ALPHABET.get(c, 1) for c in fold(text)[:MAX_CHARS]]
        out[row, :len(ids)] = ids
    return torch.from_numpy(out)


class FastText(nn.Module):
    def __init__(self, dim=64):
        super().__init__()
        self.emb = nn.EmbeddingBag(BUCKETS, dim, mode="mean", padding_idx=0)
        self.drop, self.out = nn.Dropout(.3), nn.Linear(dim, len(LABELS))

    def forward(self, x):
        return self.out(self.drop(self.emb(x)))


class CharCNN(nn.Module):
    def __init__(self, dim=48, width=96):
        super().__init__()
        self.emb = nn.Embedding(len(ALPHABET) + 2, dim, padding_idx=0)
        self.convs = nn.ModuleList(nn.Conv1d(dim, width, k, padding=k // 2) for k in (3, 5, 7, 11))
        self.drop, self.out = nn.Dropout(.4), nn.Linear(width * 4, len(LABELS))

    def forward(self, x):
        h = self.emb(x).transpose(1, 2)
        return self.out(self.drop(torch.cat([c(h).relu().amax(-1) for c in self.convs], 1)))


class CharBiGRU(nn.Module):
    def __init__(self, dim=48, hidden=96):
        super().__init__()
        self.emb = nn.Embedding(len(ALPHABET) + 2, dim, padding_idx=0)
        self.rnn = nn.GRU(dim, hidden, batch_first=True, bidirectional=True)
        self.drop, self.out = nn.Dropout(.4), nn.Linear(hidden * 2, len(LABELS))

    def forward(self, x):
        x = x[:, :max(1, int((x > 0).sum(1).max()))]
        h = self.rnn(self.emb(x))[0].masked_fill((x == 0).unsqueeze(-1), -1e4)
        return self.out(self.drop(h.amax(1)))


MODELS = {
    "nb_word": lambda s=0: make_pipeline(words(), MultinomialNB(alpha=.3)),
    "logreg_word": lambda s=0: make_pipeline(words(), LogisticRegression(max_iter=2000, class_weight="balanced")),
    "logreg_char": lambda s=0: make_pipeline(chars(), LogisticRegression(max_iter=2000, class_weight="balanced")),
    "svm_word_char": lambda s=0: make_pipeline(make_union(words(), chars()), LinearSVC(C=.5, class_weight="balanced")),
    "fasttext": lambda s=0: Torch(FastText, hashed, 15, 1e-2, s),
    "char_cnn": lambda s=0: Torch(CharCNN, char_ids, 12, 3e-3, s),
    "char_bigru": lambda s=0: Torch(CharBiGRU, char_ids, 10, 4e-3, s),
}
NEURAL = {"fasttext", "char_cnn", "char_bigru"}
