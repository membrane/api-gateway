# Working API Gateway Examples

## [Start with the Membrane API Gateway tutorials](../tutorials)

> [!IMPORTANT]
> **The tutorials are replacing these examples.** Follow the [step-by-step tutorials](../tutorials) to learn how to configure APIs with Membrane.

## Deployment and Installation

Docker is covered by the [Docker tutorial](../tutorials/docker). Other ways to deploy Membrane, such as a systemd or Windows service, are described on the [deployment page](https://www.membrane-api.io/deployment/index.html) of membrane-api.io.

## Scripting

Groovy and JavaScript scripting is covered by the [scripting tutorials](../tutorials/scripting).

Samples of scripting with JSONPath, XPath and the expression language you can find in the [JSON](../tutorials/json), [XML](../tutorials/xml) and [orchestration tutorials](../tutorials/orchestration).

## [Security](security#samples-for-api-security-with-membrane-api-gateway)

* Authentication and authorization with JWT, OAuth2 and OIDC
* **API keys** and Basic Authentication
* Cross-Origin Resource Sharing (CORS)
* JSON protection
* SSL/TLS
* IP and host-based **Access Control Lists**
* Form login
* [NTLM](../tutorials/security/80-NTLM-Backend-Authentication.yaml)
* [Rate limiting](../tutorials/rate-limiting)

### Message Validation

* [HTML-form validation](../tutorials/security/55-Form-Validation.yaml)
* [JSON-Schema validation](../tutorials/json/60-JSON-Schema-Validation.yaml)

## [Orchestration](../tutorials/orchestration)

* Authentication with external APIs
* Samples for GET and POST callouts
* Use for-loops for multiple callouts

## [Extending Membrane](extending-membrane#configuration-and-extension-examples-for-membrane-api-gateway)

* Use `if` conditions to modify behavior
* Externalize configuration with **properties** and **environment variables**
* Build reusable **plugin chains** and create [custom interceptors](../tutorials/extending-membrane)
* How to [embed Membrane](../tutorials/extending-membrane/20-Embedding-Membrane.md) into your Java applications
* Error handling
* Store messages into files and databases
* Service discovery with `etcd`



## [Message Transformation](../tutorials/transformation)

* Create dynamic API responses using [templates](../tutorials/getting-started/110-Template.yaml)
* Generic [JSON to XML](../tutorials/xml/10-JSON-to-XML.yaml) and [XML to JSON](../tutorials/xml/20-XML-to-JSON.yaml)
* Transformation with [JavaScript](../tutorials/transformation/50-JavaScript-JSON-to-JSON-Transformation.yaml)

## [Legacy Integration for XML and Web Services](web-services-soap#web-services-soap)

* [XML validation and XSLT transformation](../tutorials/xml)

### [Web Services with SOAP](web-services-soap#web-services-soap)

* [Validation of SOAP messages against WSDL](../tutorials/soap/40-WSDL-Message-Validation.yaml)
* REST to SOAP conversion and migration
* [Sample SOAP service for testing](../tutorials/soap/10-Sample-SOAP-Service.yaml)
* [SOAP proxy for a password-protected WSDL](../tutorials/soap/80-Secured-WSDL.yaml)
* How to mock **SOAP services** 
* Add SOAP headers
* SOAP versioning

## Other Protocols

### [GraphQL](../tutorials/security/50-GraphQL-Protection.yaml)

* Validate GraphQL requests

### [Web Sockets](websockets#websockets)

* STOMP over Websockets
* Writing own Web Sockets plugins

## Operation

### [YAML Configuration](yaml-configuration#yaml-configuration)

### [Monitoring and Tracing](../tutorials/operation)

* OpenTelemetry & Prometheus

### [Logging](../tutorials/logging)

* Access logs
* Structured JSON logs

## [API Testing](../tutorials/misc)
  
* API Greasing
