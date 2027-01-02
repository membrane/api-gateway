/* Copyright 2023 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.authentication.session;

import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.router.*;
import com.predic8.membrane.core.util.*;
import org.jetbrains.annotations.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;

import static java.nio.file.Files.readAllLines;

/**
 * @description A <i>user data provider</i> utilizing <code>htpasswd</code>-style files.
 * <p>
 *   The <i>htpasswdFileProvider</i> loads users from a file in the format
 *   <code>username:hash</code> (one entry per line).
 * </p>
 * <p>
 * Supported hash formats are <i>crypt(3)</i>-style hashes
 * (<code>$&lt;id&gt;$&lt;salt&gt;$&lt;hash&gt;</code>, optionally including <code>rounds=&lt;n&gt;</code>),
 * bcrypt hashes (<code>$2a$</code>, <code>$2b$</code>, <code>$2y$</code>) and argon2id hashes (<code>$argon2id$</code>)
 * with the strict format (<code>$argon2id$v=19$m=65536,t=3,p=1$...$...</code>, numbers may vary).
 * The Apache <code>$apr1$...</code> format is not supported.
 * </p>
 */
@MCElement(name="htpasswdFileProvider")
public class FileUserDataProvider extends AbstractUserDataProvider {

    private String location;

    /**
     * @description A path pointing to the htpasswd file.
     */
    @MCAttribute
    public void setLocation(String path) {
        this.location = path;
    }

    public String getLocation() { return this.location; }

    @Override
    public void init(Router router) {
        addUsersFromLines(readHtAccess());
    }

    /**
     * A htpasswd file contains nothing else.
     */
    @Override
    public Set<String> getAttributeNames() {
        return Set.of("username", "password");
    }

    private @NotNull List<String> readHtAccess() {
        List<String> lines;
        try {
            lines = readAllLines(Paths.get(location));
        } catch (NoSuchFileException e) {
            throw new ConfigurationException("""
                    FileUserDataProvider: Configuration
                    
                    Could not find file at location: %s.
                    """.formatted(location));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return lines;
    }

    private void addUsersFromLines(List<String> lines) {
        for (String line : lines) {
            var parts = line.split(":", 2);  // FIX: limit to 2 parts
            if (parts.length == 2) {
                var user = new User(parts[0], parts[1]);
                getUsersByName().put(user.getUsername(), user);
            }
        }
    }
}
