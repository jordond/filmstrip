# Module filmstrip-testing

Fakes for testing code that sits on filmstrip: a `VideoPlayer` and a `Filmstrip` with no backend under them, driven by a `TestScope`, and builders for the values they answer with. It depends on `filmstrip-core` alone, so a test classpath gets no backend. Add it to a test source set, never to an app.
