package com.selfheal.gateway.control;

import com.selfheal.gateway.routing.RouteTable;
import com.selfheal.gateway.util.Json;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ControlHandlerParseTest {

    @Test
    void validUpdateIsParsed() throws Exception {
        RouteTable table = ControlHandler.parse(Json.MAPPER.readTree("""
                {"version": 5, "routes": [
                  {"service": "catalogue", "prefix": "/api/catalogue",
                   "instances": [{"id": "selfheal-catalogue-1", "url": "http://172.20.0.5:8000"},
                                 {"id": "selfheal-catalogue-2", "url": "http://172.20.0.6:8000"}]},
                  {"service": "orders", "prefix": "/api/orders", "instances": []}
                ]}"""));
        assertEquals(5, table.version());
        assertEquals(2, table.instanceCount());
        assertEquals("orchestrator", table.source());
    }

    @Test
    void badUpdatesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> ControlHandler.parse(Json.MAPPER.readTree("{\"routes\": []}")));
        assertThrows(IllegalArgumentException.class, () -> ControlHandler.parse(Json.MAPPER.readTree(
                "{\"version\":1,\"routes\":[{\"service\":\"x\",\"prefix\":\"/internal\",\"instances\":[]}]}")));
        assertThrows(IllegalArgumentException.class, () -> ControlHandler.parse(Json.MAPPER.readTree(
                "{\"version\":1,\"routes\":[{\"service\":\"x\",\"prefix\":\"/x\",\"instances\":[{\"id\":\"a\",\"url\":\"file:///etc\"}]}]}")));
    }
}
