package com.vertical.vcapi.Util;

import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;

public class RecordObjectCloner {

@SuppressWarnings("unchecked")
    public static <T> T clone(T original) {
        if (original == null) return null;
        
        Class<?> clazz = original.getClass();
        
        // 1. Runtime check to guarantee safety since we removed the compiler restriction
        if (!clazz.isRecord()) {
            throw new IllegalArgumentException("Object is not a Java record: " + clazz.getName());
        }
        
        try {
            // 2. Extract record components
            RecordComponent[] components = clazz.getRecordComponents();
            Object[] args = new Object[components.length];
            Class<?>[] paramTypes = new Class<?>[components.length];
            
            for (int i = 0; i < components.length; i++) {
                paramTypes[i] = components[i].getType();
                args[i] = components[i].getAccessor().invoke(original);
            }
            
            // 3. Re-instantiate via the canonical constructor
            Constructor<?> constructor = clazz.getDeclaredConstructor(paramTypes);
            return (T) constructor.newInstance(args);
            
        } catch (Exception e) {
            throw new RuntimeException("Failed to generically clone record: " + clazz.getName(), e);
        }
    }
}