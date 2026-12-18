/*
 * Copyright 2024-2025 NetCracker Technology Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.qubership.integration.platform.engine.camel.components.rabbitmq;

import org.apache.camel.AsyncCallback;
import org.apache.camel.Exchange;
import org.apache.camel.TypeConversionException;
import org.apache.camel.component.springrabbit.SpringRabbitMQEndpoint;
import org.apache.camel.component.springrabbit.SpringRabbitMQProducer;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;

public class SpringRabbitMQCustomProducer extends SpringRabbitMQProducer {

    public SpringRabbitMQCustomProducer(SpringRabbitMQEndpoint endpoint) {
        super(endpoint);
    }

    @Override
    protected boolean processInOnly(Exchange exchange, AsyncCallback callback) {
        rejectPositionedByteBuffer(exchange);
        return super.processInOnly(exchange, callback);
    }

    @Override
    protected boolean processInOut(Exchange exchange, AsyncCallback callback) {
        rejectPositionedByteBuffer(exchange);
        return super.processInOut(exchange, callback);
    }

    private static void rejectPositionedByteBuffer(Exchange exchange) {
        Object body = exchange.getMessage().getBody();
        if (body instanceof ByteBuffer buffer && buffer.position() > 0) {
            throw new TypeConversionException(body, byte[].class, new BufferUnderflowException());
        }
    }
}
