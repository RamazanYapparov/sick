package com.sick.siq.xml.model;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty;
import lombok.Data;

import java.io.IOException;

@Data
public class Question {
    @JacksonXmlProperty(localName = "price", isAttribute = true)
    private int price;
    @JacksonXmlProperty(localName = "type", isAttribute = true)
    @JsonDeserialize(using = QuestionTypeDeserializer.class)
    private String type;
    private Info info;
    private Params params;
    private Scenario scenario;
    private Right right;
    private Wrong wrong;

    // Jackson XML exposes both the SIQ 5 attribute and the legacy <type name="..."/> as "type".
    public static class QuestionTypeDeserializer extends JsonDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.isExpectedStartObjectToken()) {
                return context.readTree(parser).path("name").asText();
            }
            return parser.getValueAsString();
        }
    }
}
