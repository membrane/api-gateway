---
type: fix
area: WSDL and SOAP
---
- `validator` with a WSDL: a SOAP 1.1 fault whose `faultstring` carries an `xml:lang` attribute, e.g. `<faultstring xml:lang="en">`, is now accepted, as WS-I Basic Profile 1.1 (R1016) requires. Before, such a fault from the backend was rejected and replaced by a validation fault. A `faultstring` with an explicit `xsi:type="xsd:string"` stays valid. An empty `xml:lang=""`, which XML allows, is now also accepted there and on a SOAP 1.2 `Reason/Text`.
