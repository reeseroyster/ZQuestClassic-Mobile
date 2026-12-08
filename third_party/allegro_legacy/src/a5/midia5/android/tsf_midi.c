/* SoundFont2 (TinySoundFont) MIDI output backend for Android.
 *
 * Android has no ALSA sequencer or system General MIDI synthesizer. This
 * backend receives the raw MIDI byte stream from Allegro's MIDI player,
 * synthesizes it with TinySoundFont using the bundled GM SoundFont
 * (timidity/2MGM.sf2), and feeds an Allegro 5 audio stream attached to the
 * default mixer.
 *
 * Entire file is a local edit.
 */

#include <stdlib.h>
#include <string.h>
#include <allegro5/allegro.h>
#include <allegro5/allegro_audio.h>

#include "../midia5.h"

#define TSF_IMPLEMENTATION
#include "tsf.h"

#define _TSF_SOUNDFONT_PRIMARY  "timidity/FluidR3_GM.sf2"
#define _TSF_SOUNDFONT_FALLBACK "timidity/2MGM.sf2"
#define _TSF_SAMPLE_RATE        44100
#define _TSF_BUFFERS        4
#define _TSF_SAMPLES        1024
#define _TSF_MAX_VOICES     64
#define _TSF_EVENT_STOP     ALLEGRO_GET_EVENT_TYPE('T', 'S', 'F', 'S')

typedef struct
{
	tsf * synth;
	ALLEGRO_AUDIO_STREAM * stream;
	ALLEGRO_THREAD * thread;
	ALLEGRO_MUTEX * mutex;
	ALLEGRO_EVENT_SOURCE stop_source;

	/* Raw MIDI byte parser state */
	int status;
	int expected;
	int data_idx;
	int data[2];
	bool in_sysex;
} MIDIA5_TSF_DATA;

static void * tsf_thread_proc(ALLEGRO_THREAD * thread, void * arg)
{
	MIDIA5_TSF_DATA * td = (MIDIA5_TSF_DATA *)arg;
	ALLEGRO_EVENT_QUEUE * queue = al_create_event_queue();
	ALLEGRO_EVENT event;
	void * fragment;

	if (!queue)
		return NULL;

	al_register_event_source(queue, al_get_audio_stream_event_source(td->stream));
	al_register_event_source(queue, &td->stop_source);

	while (!al_get_thread_should_stop(thread))
	{
		al_wait_for_event(queue, &event);
		if (event.type == _TSF_EVENT_STOP)
			break;
		if (event.type != ALLEGRO_EVENT_AUDIO_STREAM_FRAGMENT)
			continue;

		while ((fragment = al_get_audio_stream_fragment(td->stream)) != NULL)
		{
			al_lock_mutex(td->mutex);
			tsf_render_float(td->synth, (float *)fragment, _TSF_SAMPLES, 0);
			al_unlock_mutex(td->mutex);
			al_set_audio_stream_fragment(td->stream, fragment);
		}
	}

	al_destroy_event_queue(queue);
	return NULL;
}

static const char * tsf_pick_soundfont(void)
{
	if (al_filename_exists(_TSF_SOUNDFONT_PRIMARY))
		return _TSF_SOUNDFONT_PRIMARY;
	if (al_filename_exists(_TSF_SOUNDFONT_FALLBACK))
		return _TSF_SOUNDFONT_FALLBACK;
	return NULL;
}

int _midia5_get_platform_output_device_count(void)
{
	return tsf_pick_soundfont() ? 1 : 0;
}

const char * _midia5_get_platform_output_device_name(int device)
{
	return (device == 0) ? "TinySoundFont" : NULL;
}

void * _midia5_init_output_platform_data(MIDIA5_OUTPUT_HANDLE * hp, int device)
{
	MIDIA5_TSF_DATA * td;
	const char * sf_path;
	void * fragment;

	(void)hp;
	if (device != 0)
		return NULL;

	sf_path = tsf_pick_soundfont();
	if (!sf_path)
		return NULL;

	td = (MIDIA5_TSF_DATA *)calloc(1, sizeof(MIDIA5_TSF_DATA));
	if (!td)
		return NULL;

	td->synth = tsf_load_filename(sf_path);
	if (!td->synth)
	{
		free(td);
		return NULL;
	}

	/* -3 dB global gain leaves headroom for dense chords without clipping. */
	tsf_set_output(td->synth, TSF_STEREO_INTERLEAVED, _TSF_SAMPLE_RATE, -3.0f);
	tsf_set_max_voices(td->synth, _TSF_MAX_VOICES);
	tsf_channel_set_bank_preset(td->synth, 9, 128, 0);

	td->mutex = al_create_mutex();
	if (!td->mutex)
	{
		tsf_close(td->synth);
		free(td);
		return NULL;
	}

	td->stream = al_create_audio_stream(
		_TSF_BUFFERS, _TSF_SAMPLES, _TSF_SAMPLE_RATE,
		ALLEGRO_AUDIO_DEPTH_FLOAT32, ALLEGRO_CHANNEL_CONF_2);
	if (!td->stream)
	{
		al_destroy_mutex(td->mutex);
		tsf_close(td->synth);
		free(td);
		return NULL;
	}

	while ((fragment = al_get_audio_stream_fragment(td->stream)) != NULL)
	{
		al_fill_silence(fragment, _TSF_SAMPLES, ALLEGRO_AUDIO_DEPTH_FLOAT32, ALLEGRO_CHANNEL_CONF_2);
		al_set_audio_stream_fragment(td->stream, fragment);
	}

	if (!al_attach_audio_stream_to_mixer(td->stream, al_get_default_mixer()))
	{
		al_destroy_audio_stream(td->stream);
		al_destroy_mutex(td->mutex);
		tsf_close(td->synth);
		free(td);
		return NULL;
	}

	al_set_audio_stream_playing(td->stream, true);
	al_init_user_event_source(&td->stop_source);

	td->thread = al_create_thread(tsf_thread_proc, td);
	if (!td->thread)
	{
		al_destroy_user_event_source(&td->stop_source);
		al_destroy_audio_stream(td->stream);
		al_destroy_mutex(td->mutex);
		tsf_close(td->synth);
		free(td);
		return NULL;
	}

	al_start_thread(td->thread);
	return td;
}

void _midia5_free_output_platform_data(MIDIA5_OUTPUT_HANDLE * hp)
{
	MIDIA5_TSF_DATA * td;
	ALLEGRO_EVENT ev;

	if (!hp || !hp->platform_data)
		return;

	td = (MIDIA5_TSF_DATA *)hp->platform_data;
	al_set_thread_should_stop(td->thread);
	ev.type = _TSF_EVENT_STOP;
	al_emit_user_event(&td->stop_source, &ev, NULL);
	al_join_thread(td->thread, NULL);
	al_destroy_thread(td->thread);
	al_destroy_user_event_source(&td->stop_source);
	al_destroy_audio_stream(td->stream);
	al_destroy_mutex(td->mutex);
	tsf_close(td->synth);
	free(td);
	hp->platform_data = NULL;
}

static void tsf_dispatch_message(MIDIA5_TSF_DATA * td)
{
	int type = td->status & 0xF0;
	int ch = td->status & 0x0F;

	al_lock_mutex(td->mutex);
	switch (type)
	{
		case 0x80:
			tsf_channel_note_off(td->synth, ch, td->data[0]);
			break;
		case 0x90:
			if (td->data[1] == 0)
				tsf_channel_note_off(td->synth, ch, td->data[0]);
			else
				tsf_channel_note_on(td->synth, ch, td->data[0], td->data[1] / 127.0f);
			break;
		case 0xB0:
			tsf_channel_midi_control(td->synth, ch, td->data[0], td->data[1]);
			break;
		case 0xC0:
			tsf_channel_set_presetnumber(td->synth, ch, td->data[0], ch == 9);
			break;
		case 0xE0:
			tsf_channel_set_pitchwheel(td->synth, ch, (td->data[0] & 0x7F) | ((td->data[1] & 0x7F) << 7));
			break;
		default:
			break;
	}
	al_unlock_mutex(td->mutex);
}

void _midia5_platform_send_data(MIDIA5_OUTPUT_HANDLE * hp, int raw)
{
	MIDIA5_TSF_DATA * td;
	int b = raw & 0xFF;

	if (!hp || !hp->platform_data)
		return;

	td = (MIDIA5_TSF_DATA *)hp->platform_data;

	/* Ignore single-byte real-time messages without disturbing running status. */
	if (b >= 0xF8)
		return;

	if (b == 0xF0)
	{
		td->in_sysex = true;
		td->status = 0;
		td->expected = 0;
		return;
	}
	if (b == 0xF7)
	{
		td->in_sysex = false;
		return;
	}
	if (td->in_sysex)
	{
		if (b < 0x80)
			return;
		td->in_sysex = false;
	}

	if (b >= 0x80)
	{
		if (b >= 0xF0)
		{
			/* Other system common messages: drop cleanly. */
			td->status = 0;
			td->expected = 0;
			return;
		}
		td->status = b;
		td->data_idx = 0;
		switch (b & 0xF0)
		{
			case 0xC0:
			case 0xD0:
				td->expected = 1;
				break;
			default:
				td->expected = 2;
				break;
		}
		return;
	}

	if (td->expected <= 0)
		return;

	td->data[td->data_idx++] = b;
	if (td->data_idx >= td->expected)
	{
		tsf_dispatch_message(td);
		/* Keep td->status and td->expected for MIDI running status. */
		td->data_idx = 0;
	}
}

void _midia5_platform_reset_output_device(MIDIA5_OUTPUT_HANDLE * hp)
{
	MIDIA5_TSF_DATA * td;

	if (!hp || !hp->platform_data)
		return;

	td = (MIDIA5_TSF_DATA *)hp->platform_data;
	al_lock_mutex(td->mutex);
	tsf_reset(td->synth);
	tsf_channel_set_bank_preset(td->synth, 9, 128, 0);
	al_unlock_mutex(td->mutex);
}

bool _midia5_platform_set_output_gain(MIDIA5_OUTPUT_HANDLE * hp, float gain)
{
	MIDIA5_TSF_DATA * td;

	if (!hp || !hp->platform_data)
		return false;

	td = (MIDIA5_TSF_DATA *)hp->platform_data;
	if (gain < 0.0f) gain = 0.0f;
	if (gain > 1.0f) gain = 1.0f;
	return al_set_audio_stream_gain(td->stream, gain);
}
