# Link Shortener

Java 17 console app. Browser required to open links.

    javac --release 17 Main.java
    java Main

    new https://example.com 3
    login <uuid>
    list
    limit <code> <limit>
    delete <code>
    open <short-link>
    quit

Keep your UUID private. Use it to log in and manage your links. Open links with `open` or paste them at the prompt.

Run one instance per `links.properties` file. The last allowed visit counts when Java launches the browser. Links expire after 24 hours, even while the console waits for input. Owner notices appear at the next prompt or login.
