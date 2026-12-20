package com.sick.siq.xml.model;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty;
import lombok.Data;

import java.io.IOException;

@Data
public class NumberSet {
    @JacksonXmlProperty(localName = "minimum", isAttribute = true)
    @JsonDeserialize(using = PriceIntegerDeserializer.class)
    private Integer minimum = 0;
    @JacksonXmlProperty(localName = "maximum", isAttribute = true)
    @JsonDeserialize(using = PriceIntegerDeserializer.class)
    private Integer maximum = 0;
    @JacksonXmlProperty(localName = "step", isAttribute = true)
    @JsonDeserialize(using = PriceIntegerDeserializer.class)
    private Integer step = 0;

    // Invalid prices belong to one question, not a fatal XML parsing error.
    public static class PriceIntegerDeserializer extends JsonDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            try {
                return Integer.valueOf(parser.getValueAsString().trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }
}
