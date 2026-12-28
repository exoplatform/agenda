package org.exoplatform.agenda.model;

import org.apache.commons.lang3.StringUtils;

import lombok.*;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class RemoteProvider implements Cloneable {

  private long    id;

  private String  name;

  private String  apiKey;

  @ToString.Exclude
  private String  secretKey;

  private boolean enabled;

  private Boolean oauth;

  /**
   * Whether a secret is stored, on a copy that doesn't carry it.
   */
  private boolean secretKeyStored;

  public RemoteProvider(long id, String name, String apiKey, String secretKey, boolean enabled, Boolean oauth) {
    this(id, name, apiKey, secretKey, enabled, oauth, false);
  }

  /**
   * @return true when the connector has a secret, carried by this object or not
   */
  public boolean isSecretKeyStored() {
    return secretKeyStored || StringUtils.isNotBlank(secretKey);
  }

  /**
   * @return a copy without the secret.
   */
  public RemoteProvider withoutSecretKey() {
    return new RemoteProvider(id, name, apiKey, null, enabled, oauth, isSecretKeyStored());
  }

  @Override
  public RemoteProvider clone() { // NOSONAR
    return new RemoteProvider(id, name, apiKey, secretKey, enabled, oauth, secretKeyStored);
  }

}
