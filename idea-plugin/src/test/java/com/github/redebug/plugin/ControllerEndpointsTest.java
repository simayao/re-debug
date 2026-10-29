package com.github.redebug.plugin;

import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;
import com.intellij.psi.PsiJavaFile;
import java.util.List;

public class ControllerEndpointsTest extends LightJavaCodeInsightFixtureTestCase {
    @Override protected void setUp() throws Exception {
        super.setUp();
        myFixture.addClass("package java.lang; public final class String {}");
        myFixture.addClass("package org.springframework.web.bind.annotation; public enum RequestMethod { GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS }");
        myFixture.addClass("package org.springframework.web.bind.annotation; public @interface RequestMapping { String[] value() default {}; String[] path() default {}; RequestMethod[] method() default {}; }");
        myFixture.addClass("package org.springframework.web.bind.annotation; public @interface PostMapping { String[] value() default {}; String[] path() default {}; }");
    }

    public void testCombinesConstantsAliasesAndMultiplePaths() {
        var file = (PsiJavaFile) myFixture.configureByText("CreditController.java", """
            import org.springframework.web.bind.annotation.*;
            @RequestMapping({"/credit", "/v2/credit"}) class CreditController {
                static final String APPLY = "/apply";
                @PostMapping(path = {APPLY, "/submit"}) void apply() {}
                void helper() {}
            }
            """);
        assertNotNull(file.getClasses()[0].getFields()[0].computeConstantValue());
        var methods = file.getClasses()[0].getMethods();
        assertEquals(List.of(new ControllerEndpoints.Endpoint("POST", "/credit/apply"),
            new ControllerEndpoints.Endpoint("POST", "/credit/submit"),
            new ControllerEndpoints.Endpoint("POST", "/v2/credit/apply"),
            new ControllerEndpoints.Endpoint("POST", "/v2/credit/submit")), ControllerEndpoints.find(methods[0]));
        assertEmpty(ControllerEndpoints.find(methods[1]));
    }

    public void testMethodArrayAndUnresolvedConfiguration() {
        var file = (PsiJavaFile) myFixture.configureByText("Routes.java", """
            import org.springframework.web.bind.annotation.*;
            class Routes {
                @RequestMapping(value="/item", method={RequestMethod.GET, RequestMethod.POST}) void item() {}
                @PostMapping("${dynamic.path}") void dynamic() {}
            }
            """);
        var methods = file.getClasses()[0].getMethods();
        assertEquals(List.of(new ControllerEndpoints.Endpoint("GET", "/item"),
            new ControllerEndpoints.Endpoint("POST", "/item")), ControllerEndpoints.find(methods[0]));
        assertEmpty(ControllerEndpoints.find(methods[1]));
    }
}
