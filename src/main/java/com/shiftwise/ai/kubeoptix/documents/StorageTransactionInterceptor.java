package com.shiftwise.ai.kubeoptix.documents;

import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;
import jakarta.ws.rs.GET;

@StorageTransaction
@Interceptor
@Priority(Interceptor.Priority.APPLICATION)
public class StorageTransactionInterceptor {
    @Inject
    DocumentStore store;

    @AroundInvoke
    Object transact(InvocationContext context) throws Exception {
        StorageTransaction annotation = context.getMethod().getAnnotation(StorageTransaction.class);
        boolean readOnly = context.getMethod().isAnnotationPresent(GET.class)
                || (annotation != null && annotation.readOnly());
        return store.transaction(!readOnly, context::proceed);
    }
}
