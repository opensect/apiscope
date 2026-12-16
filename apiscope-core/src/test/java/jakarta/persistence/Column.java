package jakarta.persistence;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * TEST-ONLY stand-in: APIScope core deliberately has no JPA dependency
 * and reads {@code @Column} reflectively by name. This annotation lets
 * graph tests prove that reflective reading works. Never packaged.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.METHOD})
public @interface Column {
    String name() default "";
    boolean unique() default false;
    boolean nullable() default true;
    int length() default 255;
}
