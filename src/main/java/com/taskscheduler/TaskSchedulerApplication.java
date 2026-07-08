package com.taskscheduler;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

// @SpringBootApplication is a convenience annotation that combines three annotations:
//
//   @Configuration     — marks this class as a source of Spring bean definitions
//                        (like a DI container setup file in ASP.NET Core)
//
//   @EnableAutoConfiguration — tells Spring Boot to automatically configure beans based
//                        on what's on the classpath. Found spring-web? Auto-configure
//                        an embedded Tomcat. Found spring-data-jpa? Auto-configure
//                        Hibernate. This is the magic that eliminates XML config.
//
//   @ComponentScan     — tells Spring to scan this package and all sub-packages for
//                        classes annotated with @Component, @Service, @Repository,
//                        @Controller, etc., and register them as beans in the
//                        application context. Like builder.Services.Scan() in .NET.
//
// By placing this in the root package (com.taskscheduler), the component scan
// automatically covers every sub-package: controller, service, repository, etc.
// @EnableScheduling activates Spring's background task scheduler.
// Without it, every @Scheduled annotation in the codebase is silently ignored —
// the methods compile and load fine but never actually run.
// It creates one background thread (the "task scheduler thread") that fires
// @Scheduled methods according to their configured interval.
@SpringBootApplication
@EnableScheduling
public class TaskSchedulerApplication {

    // This is your entry point — identical in concept to Program.cs in ASP.NET Core.
    // SpringApplication.run() does everything:
    //   1. Creates the Spring application context (IoC container)
    //   2. Runs auto-configuration
    //   3. Starts the embedded Tomcat server
    //   4. Begins accepting HTTP requests
    public static void main(String[] args) {
        SpringApplication.run(TaskSchedulerApplication.class, args);
    }
}
