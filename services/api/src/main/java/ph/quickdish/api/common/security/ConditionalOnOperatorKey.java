package ph.quickdish.api.common.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Registers the annotated bean only when {@code QUICKDISH_OPERATOR_KEY} (property
 * {@code quickdish.operator.key}) is configured with a non-blank value. Used so the internal
 * operator API does not exist at all in an environment that has no operator key.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
@Conditional(ConditionalOnOperatorKey.OperatorKeyConfigured.class)
public @interface ConditionalOnOperatorKey {

    /** The property that carries the operator key. */
    String PROPERTY = "quickdish.operator.key";

    /** Matches when the property is present and not blank. */
    class OperatorKeyConfigured implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String key = context.getEnvironment().getProperty(PROPERTY);
            return key != null && !key.isBlank();
        }
    }
}