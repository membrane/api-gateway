/* Copyright 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.http.xml;

import com.fasterxml.jackson.core.*;
import com.predic8.membrane.core.config.*;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.util.json.JsonReadLimits;
import org.w3c.dom.*;

import javax.xml.parsers.*;
import javax.xml.stream.*;
import java.io.*;
import java.util.*;

import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;

class JSONBody extends AbstractXmlElement {

	private final Message msg;

	public JSONBody(Message msg) {
		this.msg = msg;
	}

	@Override
	public void write(XMLStreamWriter out) throws XMLStreamException {
		out.writeAttribute("type", "json");
		try (final var body = msg.getBodyAsStreamDecoded();
			 final var jp = JsonReadLimits.jsonFactory().createParser(body)) {
			final var names = newDocument();
			final List<String> stack = new ArrayList<>();
			String name = "root";
			OUTER:
				while (jp.nextToken() != null) {
					switch (jp.getCurrentToken()) {
					case START_OBJECT:
						if (name != null) {
							stack.add(name);
							out.writeStartElement(name);
							out.writeAttribute("type", "o");
							name = null;
						}
						break;
					case END_OBJECT:
						out.writeEndElement();
						name = stack.remove(stack.size()-1);
						if (stack.isEmpty())
							break OUTER;
						break;
					case FIELD_NAME:
						name = elementName(names, jp.getCurrentName());
						break;
					case START_ARRAY:
						if (name != null) {
							stack.add(name);
							out.writeStartElement(name);
							out.writeAttribute("type", "a");
						}
						name = "item";
						break;
					case END_ARRAY:
						out.writeEndElement();
						name = stack.remove(stack.size()-1);
						if (stack.isEmpty())
							break OUTER;
						break;
					case VALUE_TRUE:
					case VALUE_FALSE:
						out.writeStartElement(name);
						out.writeAttribute("type", "b");
						out.writeCharacters(Boolean.toString(jp.getBooleanValue()));
						out.writeEndElement();
						break;
					case VALUE_NULL:
						out.writeStartElement(name);
						out.writeAttribute("type", "n");
						out.writeAttribute("isNull", "true");
						out.writeEndElement();
						break;
					case VALUE_STRING:
					case VALUE_NUMBER_INT:
					case VALUE_NUMBER_FLOAT:
						out.writeStartElement(name);
						out.writeAttribute("type",
								jp.getCurrentToken() == JsonToken.VALUE_STRING ? "s" :
									jp.getCurrentToken() == JsonToken.VALUE_NUMBER_INT ? "i" :
								"f");
						out.writeCharacters(jp.getText());
						out.writeEndElement();
						break;
					case VALUE_EMBEDDED_OBJECT:
					case NOT_AVAILABLE:
						throw new RuntimeException(jp.getCurrentToken().toString());
					}
				}

		} catch (IOException e) {
			throw new RuntimeException(e);
		}
    }

	/**
	 * The writer does not check the name, so the document would not be well-formed or have another structure.
	 * createElement accepts the same names as the JDK's parser, but also names with a colon.
	 */
	private static String elementName(Document names, String fieldName) throws XMLStreamException {
		try {
			if (fieldName.indexOf(':') == -1)
				return names.createElement(fieldName).getTagName();
		} catch (DOMException ignored) {
			// not an XML name
		}
		throw new XMLStreamException("JSON field name \"%s\" cannot be used as the name of an XML element."
				.formatted(escapeControlCharsForLog(fieldName)));
	}

	private static Document newDocument() throws XMLStreamException {
		try {
			return DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().newDocument();
		} catch (ParserConfigurationException e) {
			throw new XMLStreamException(e);
		}
	}

}
