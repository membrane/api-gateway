---
type: fix
area: Plugins
---
- A body whose Content-Type has parameters that do not parse, e.g. SOAP 1.2 with an unquoted action (`application/soap+xml; action=http://x/y`), is read by its type instead of failing because of the Content-Type. `xmlProtection` and `jsonProtection` inspect such a body, or skip it with `otherContentTypes: skip`, instead of answering `400`; `clamAntiVirus` scans it instead of rejecting it as invalid content; expressions and validators read it. A Content-Type is still rejected if the type alone is not enough: multipart (its boundary is a parameter), several media types, a declared charset among the broken parameters, conflicting parameters, or several Content-Type fields.
