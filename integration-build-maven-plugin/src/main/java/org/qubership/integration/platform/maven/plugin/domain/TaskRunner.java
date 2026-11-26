package org.qubership.integration.platform.maven.plugin.domain;

import org.qubership.integration.platform.maven.plugin.domain.configuration.ApplicationConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

public class TaskRunner {
    public <T> void execute(BiConsumer<ApplicationContext, TaskContext<T>> task, TaskContext<T> taskContext) {
        execute(task, taskContext, context -> { });
    }

    /**
     * Runs the task on a context that carries {@link ApplicationConfiguration}, letting the caller register its
     * own configurations and property sources before the context refreshes.
     */
    public <T> void execute(
        BiConsumer<ApplicationContext, TaskContext<T>> task,
        TaskContext<T> taskContext,
        Consumer<AnnotationConfigApplicationContext> beforeRefresh
    ) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(ApplicationConfiguration.class);
            beforeRefresh.accept(context);
            context.refresh();
            task.accept(context, taskContext);
        }
    }
}
