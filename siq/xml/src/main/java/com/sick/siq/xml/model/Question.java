package com.sick.siq.xml.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class Question {
    @JacksonXmlProperty(localName = "price", isAttribute = true)
    private int price;
    @JsonIgnore
    private String type;
    @JsonIgnore
    private List<Param> legacyParams;
    private Info info;
    private Params params;
    private Scenario scenario;
    private Right right;
    private Wrong wrong;

    @JsonIgnore
    public String getType() {
        return type;
    }

    @JsonIgnore
    public void setType(String type) {
        this.type = type;
    }

    // Both the SIQ 5 attribute and legacy <type name="..."><param .../></type>
    // arrive as "type". Keep the legacy parameters as well as its name.
    @JsonSetter("type")
    public void readType(JsonNode node) {
        if (!node.isObject()) {
            type = node.asText();
            return;
        }
        type = node.path("name").asText();
        legacyParams = new ArrayList<>();
        JsonNode params = node.path("param");
        if (params.isArray()) {
            params.forEach(this::readLegacyParam);
        } else if (params.isObject()) {
            readLegacyParam(params);
        }
    }

    private void readLegacyParam(JsonNode node) {
        Param param = new Param();
        param.setName(node.path("name").asText());
        param.setValue(node.path("").asText());
        legacyParams.add(param);
    }
}
