package org.springframework.test.context;
public interface TestExecutionListener { default void afterTestClass(TestContext context) throws Exception { } }
