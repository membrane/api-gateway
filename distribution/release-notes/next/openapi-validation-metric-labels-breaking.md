---
type: breaking
area: OpenAPI
---
- `prometheus`: The metric `membrane_openapi_validation` no longer has the labels `path` and `jsonpointer`. Use `uritemplate` instead of `path`. The label `entity` is empty for the entity types `PATH`, `METHOD` and `MEDIA_TYPE`, and `method` is `other` for methods that Membrane does not know. Each API reports about 10,000 combinations of labels at most; further errors are counted in one time series in which all these labels are `other`. Dashboards and alerts that use the removed labels have to be updated.
