package org.springframework.context;
public interface ConfigurableApplicationContext extends ApplicationContext { org.springframework.beans.factory.config.ConfigurableListableBeanFactory getBeanFactory(); }
