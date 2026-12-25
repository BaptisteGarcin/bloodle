package org.springframework.beans.factory.config;
/** What bloodle calls of Spring: only compiled against, never packaged. */
public interface ConfigurableListableBeanFactory {
    String[] getBeanDefinitionNames();
    String[] getSingletonNames();
    Object getSingleton(String name);
    Class<?> getType(String name, boolean init);
    BeanDefinition getMergedBeanDefinition(String name);
}
