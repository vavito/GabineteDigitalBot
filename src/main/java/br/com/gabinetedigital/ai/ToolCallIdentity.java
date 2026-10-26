package br.com.gabinetedigital.ai;

import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Canonical identity excludes provider call ids and JSON property ordering. */
public final class ToolCallIdentity {
    private ToolCallIdentity() {}
    public static String key(ObjectMapper mapper, String name, String arguments) {
        return name+":"+mapper.writeValueAsString(canonical(mapper.readTree(arguments)));
    }
    private static Object canonical(JsonNode node) {
        if(node.isObject()) {
            var result=new TreeMap<String,Object>();
            node.propertyNames().forEach(k->result.put(k,canonical(node.path(k))));
            return result;
        }
        if(node.isArray()) { var result=new ArrayList<Object>(); node.forEach(n->result.add(canonical(n))); return result; }
        if(node.isNumber()) return new java.math.BigDecimal(node.toString()).stripTrailingZeros();
        return node;
    }
}
