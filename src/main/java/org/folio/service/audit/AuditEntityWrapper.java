package org.folio.service.audit;

public class AuditEntityWrapper<T, P> {

  private T entity;
  private T originalEntity;
  private P parentEntity;

  public AuditEntityWrapper() {
  }

  public AuditEntityWrapper(T entity, T originalEntity, P parentEntity) {
    this.entity = entity;
    this.originalEntity = originalEntity;
    this.parentEntity = parentEntity;
  }

  public static <T, P> AuditEntityWrapper<T, P> of(T entity, T originalEntity) {
    return new AuditEntityWrapper<>(entity, originalEntity, null);
  }

  public static <T, P> AuditEntityWrapper<T, P> of(T entity, T originalEntity, P parentEntity) {
    return new AuditEntityWrapper<>(entity, originalEntity, parentEntity);
  }

  public T getEntity() {
    return entity;
  }

  public void setEntity(T entity) {
    this.entity = entity;
  }

  public T getOriginalEntity() {
    return originalEntity;
  }

  public void setOriginalEntity(T originalEntity) {
    this.originalEntity = originalEntity;
  }

  public P getParentEntity() {
    return parentEntity;
  }

  public void setParentEntity(P parentEntity) {
    this.parentEntity = parentEntity;
  }

}
