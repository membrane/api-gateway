<?xml version="1.0" encoding="UTF-8"?>
<schema xmlns="http://www.ascc.net/xml/schematron">

    <pattern name="Number of legs">
        <rule context="animal[@species='parrot']">
            <assert test="@legs = 2"><value-of select="."/> is a parrot and must have 2 legs.</assert>
        </rule>
        <rule context="animal[@species='dog' or @species='cat']">
            <assert test="@legs = 4"><value-of select="."/> is a dog or cat and must have 4 legs.</assert>
        </rule>
    </pattern>

</schema>
