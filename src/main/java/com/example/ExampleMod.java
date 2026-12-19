package com.example;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;

public final class ExampleMod implements ModInitializer {
	public static final String MOD_ID = "modid";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		if (!"1".equals(System.getenv("SEEDCRACK_PROBE"))) {
			return;
		}

		// load the local probe reflectively so clean checkouts compile without it
		try {
			final Class<?> probeClass = Class.forName("com.example.CarverProbe");
			final Method runAndHalt = probeClass.getMethod("runAndHalt", MinecraftServer.class);

			ServerLifecycleEvents.SERVER_STARTED.register(server -> {
				try {
					runAndHalt.invoke(null, server);
				} catch (final Exception e) {
					throw new RuntimeException(e);
				}
			});
		} catch (final ClassNotFoundException ignored) {
		} catch (final Exception e) {
			LOGGER.error("Failed to attach local carver probe", e);
		}
	}
}
