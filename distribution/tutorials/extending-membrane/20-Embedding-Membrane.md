# Embedding Membrane into a Java Application

Add API Gateway functionality to your own Java application by embedding Membrane. Your application
can then route, secure and transform API calls itself, without a separate gateway to install and
operate. Interceptors run in the same process and can use the objects of your application directly.

All it takes is the Membrane dependency and a couple of lines of code:

```java
var api = new APIProxy();
api.setKey(new APIProxyKey(2000));
api.getTarget().setUrl("https://api.predic8.de");

var router = new DefaultRouter();
router.add(api);
router.start();
```

The example in this tutorial also adds an interceptor that uses data from the application.

Look at [MyApplication.java](embedding-membrane/src/main/java/io/membrane_api/MyApplication.java)
and [GreetingInterceptor.java](embedding-membrane/src/main/java/io/membrane_api/GreetingInterceptor.java)
first.

## 1. Start the application

Run the command in this directory:

```sh
mvn -f embedding-membrane/pom.xml compile exec:java
```

Wait for the log line `Gateway is listening on port 2000.`

## 2. Call the API

```sh
curl -i localhost:2000
```

The response comes from `api.predic8.de` and has the header of the interceptor:

```
X-Hello: Hello from my application!
```

Stop the application with Ctrl-C.

## Notes

- Building requires JDK 21 or newer and Maven.
- To use Membrane in your own project, copy the `service-proxy-core` dependency from the
  [pom.xml](embedding-membrane/pom.xml). If your application does not use Log4j 2 yet, copy the
  `log4j-slf4j2-impl` dependency as well. Membrane needs it at runtime.
- `GreetingInterceptor` gets its text in the constructor. You can pass any object of your
  application to an interceptor in the same way, e.g. a service or a repository.
