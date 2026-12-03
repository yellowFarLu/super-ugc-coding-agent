package com.dimension.codeassistant.memory;

import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

public class MemoryExtractionSchedulingTestInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private static final String PROCESSOR_BEAN_NAME =
            "org.springframework.context.annotation.internalScheduledAnnotationProcessor";

    @Override
    public void initialize(ConfigurableApplicationContext applicationContext) {
        if (applicationContext instanceof GenericApplicationContext context) {
            context.addBeanFactoryPostProcessor(beanFactory -> {
                if (beanFactory.containsBeanDefinition(PROCESSOR_BEAN_NAME)) {
                    BeanDefinitionRegistry registry = (BeanDefinitionRegistry) beanFactory;
                    registry.removeBeanDefinition(PROCESSOR_BEAN_NAME);
                    registry.registerBeanDefinition(PROCESSOR_BEAN_NAME,
                            new RootBeanDefinition(NoMemoryExtractionSchedulingProcessor.class));
                }
            });
        }
    }

    public static class NoMemoryExtractionSchedulingProcessor extends ScheduledAnnotationBeanPostProcessor {

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (bean instanceof MemoryExtractionWorker
                    || bean instanceof com.dimension.codeassistant.memory.history.HistoricalEventExtractionWorker) {
                return bean;
            }
            return super.postProcessAfterInitialization(bean, beanName);
        }
    }
}
