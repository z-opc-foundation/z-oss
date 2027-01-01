package com.zifang.z.oss.api.controller;

import com.zifang.z.oss.api.config.AuthenticationInterceptor;
import com.zifang.z.oss.common.exception.ObjectException;
import com.zifang.z.oss.core.domain.entity.OssObject;
import com.zifang.z.oss.core.domain.entity.OssUser;
import com.zifang.z.oss.core.domain.service.IOssObjectService;
import com.zifang.z.oss.core.provider.OssPartInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.WebApplicationContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@WebMvcTest(ObjectController.class)
class ObjectMultipartControllerTest {

    @Autowired
    private WebApplicationContext context;

    @MockBean
    private IOssObjectService objectService;

    private ObjectController controller;
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        controller = context.getBean(ObjectController.class);
        request = new MockHttpServletRequest("POST", "/api/v1/object/multipart/complete");
        OssUser user = new OssUser();
        user.setId(1L);
        request.setAttribute(AuthenticationInterceptor.ATTR_USER, user);
    }

    @Test
    @SuppressWarnings("unchecked")
    void completeMultipartAcceptsStringSizeFromJsonRoundTrip() {
        OssObject object = new OssObject();
        object.setObjectKey("mp/big.txt");
        object.setContentLength(28L);
        object.setIsFolder(0);
        when(objectService.completeMultipart(eq("bucket"), eq("mp/big.txt"), eq("upload-1"), any(), eq(1L)))
                .thenReturn(object);

        List<Map<String, Object>> parts = new ArrayList<>();
        Map<String, Object> part1 = new HashMap<>();
        part1.put("partNumber", 1);
        part1.put("etag", "e1");
        part1.put("size", "14");
        parts.add(part1);
        Map<String, Object> part2 = new HashMap<>();
        part2.put("partNumber", "2");
        part2.put("etag", "e2");
        part2.put("size", 14);
        parts.add(part2);

        controller.completeMultipart("bucket", "mp/big.txt", "upload-1", parts, request);

        ArgumentCaptor<List<OssPartInfo>> captor = ArgumentCaptor.forClass(List.class);
        verify(objectService).completeMultipart(eq("bucket"), eq("mp/big.txt"), eq("upload-1"), captor.capture(), eq(1L));
        List<OssPartInfo> infos = captor.getValue();
        assertEquals(2, infos.size());
        assertEquals(1, infos.get(0).getPartNumber());
        assertEquals(14L, infos.get(0).getSize());
        assertEquals(2, infos.get(1).getPartNumber());
        assertEquals(14L, infos.get(1).getSize());
    }

    @Test
    void completeMultipartRejectsNonNumericSize() {
        List<Map<String, Object>> parts = new ArrayList<>();
        Map<String, Object> part = new HashMap<>();
        part.put("partNumber", 1);
        part.put("size", "not-a-number");
        parts.add(part);

        ObjectException error = assertThrows(ObjectException.class,
                () -> controller.completeMultipart("bucket", "mp/big.txt", "upload-1", parts, request));
        assertEquals("parts[].size 不是整数: not-a-number", error.getMessage());
    }
}
