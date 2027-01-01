---
type: breaking
area: Plugins
---
- `rewriter`: with `do: rewrite`, only the scheme and host written literally in `to` can replace those of the target, as for redirects. A `to` with a group inside the host, e.g. `http://$1.example.com/$2`, answers every request with `400`. Write one rule per host instead.
- `rewriter`: a `to` that names an internal API has to be written with slashes, e.g. `internal://orders/$1`. `internal:orders/$1` is taken for a path.
