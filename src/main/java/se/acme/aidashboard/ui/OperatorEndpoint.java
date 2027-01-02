package se.acme.aidashboard.ui;

import jakarta.ws.rs.NameBinding;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@NameBinding
@Retention( RetentionPolicy.RUNTIME )
@Target( ElementType.TYPE )
@interface OperatorEndpoint
{
}
