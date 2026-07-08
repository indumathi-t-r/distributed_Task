package com.taskscheduler.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.StringRedisSerializer;

// ─── Why do we need this config file? ────────────────────────────────────────
//
// Spring Boot auto-configures a RedisTemplate<Object, Object> by default.
// The default serializer is JdkSerializationRedisSerializer — it writes Java
// objects as binary blobs. That means keys look like this in Redis:
//
//   "\xac\xed\x00\x05t\x00\ttask:queue"
//
// instead of the human-readable:
//
//   "task:queue"
//
// This makes it impossible to inspect the queue with redis-cli, impossible to
// share the queue with a service written in another language, and a source of
// hard-to-debug corruption bugs.
//
// We override it to use StringRedisSerializer for both keys and values —
// everything stored in Redis is a plain UTF-8 string.

// @Configuration marks this class as a source of @Bean definitions.
// Spring reads it during startup and registers the returned objects in the IoC container.
// Like a static factory class where Spring controls when to call each factory method.
@Configuration
public class RedisConfig {

    // @Bean tells Spring: "call this method at startup and keep the returned object
    // as a singleton bean". Any class that declares RedisTemplate<String, String>
    // as a constructor parameter will receive this exact instance.
    //
    // RedisConnectionFactory is auto-created by Spring Boot from application.yml:
    //   spring.data.redis.host / port → Lettuce connection pool → factory
    // We accept it as a parameter and Spring injects it automatically.
    @Bean
    public RedisTemplate<String, String> redisTemplate(RedisConnectionFactory factory) {
        RedisTemplate<String, String> template = new RedisTemplate<>();
        template.setConnectionFactory(factory);

        // StringRedisSerializer encodes/decodes using UTF-8.
        // Apply it to all four serializer slots:
        //   key / value         → used by opsForValue(), opsForList(), etc.
        //   hashKey / hashValue → used by opsForHash()
        StringRedisSerializer stringSerializer = new StringRedisSerializer();
        template.setKeySerializer(stringSerializer);
        template.setValueSerializer(stringSerializer);
        template.setHashKeySerializer(stringSerializer);
        template.setHashValueSerializer(stringSerializer);

        // afterPropertiesSet() finalizes the template's internal state.
        // Normally Spring calls this automatically for beans created via XML or
        // component scan, but since we're creating it manually inside a @Bean method
        // we must call it ourselves.
        template.afterPropertiesSet();
        return template;
    }
}
